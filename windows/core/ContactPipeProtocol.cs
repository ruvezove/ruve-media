using System.Buffers.Binary;
using System.Text;
using System.Text.Json;

namespace Ruve.Media;

public sealed record ContactPipeRequest(string Id,string Query);
public static class ContactPipeProtocol
{
    public const int MaxRequest=512,MaxResponse=8192;
    static readonly UTF8Encoding Utf8=new(false,true);
    public static async Task<byte[]?> ReadFrame(Stream stream,CancellationToken cancellation){
        byte[] length=new byte[4];
        await stream.ReadExactlyAsync(length,cancellation);
        int size=BinaryPrimitives.ReadInt32LittleEndian(length);
        if(size is <=0 or >MaxRequest)return null;
        byte[] data=new byte[size];
        await stream.ReadExactlyAsync(data,cancellation);
        return data;
    }
    public static ContactPipeRequest? Parse(byte[] bytes,long now){
        if(bytes.Length is 0 or >MaxRequest)return null;
        try{
            using var doc=JsonDocument.Parse(Utf8.GetString(bytes),new JsonDocumentOptions{MaxDepth=2});
            if(doc.RootElement.ValueKind!=JsonValueKind.Object)return null;
            var map=new Dictionary<string,JsonElement>(StringComparer.Ordinal);
            foreach(var value in doc.RootElement.EnumerateObject())if(!map.TryAdd(value.Name,value.Value))return null;
            if(map.Count!=5||!map.TryGetValue("v",out var v)||v.ValueKind!=JsonValueKind.Number||!v.TryGetInt32(out int version)||version!=1||
               !map.TryGetValue("id",out var nonce)||nonce.ValueKind!=JsonValueKind.String||!MediaSource.ValidId(nonce.GetString())||
               !map.TryGetValue("kind",out var kind)||kind.ValueKind!=JsonValueKind.String||kind.GetString()!="contacts.search"||
               !map.TryGetValue("query",out var q)||q.ValueKind!=JsonValueKind.String||!ContactBroker.ValidQuery(q.GetString())||
               !map.TryGetValue("issuedAtUnixMs",out var issued)||issued.ValueKind!=JsonValueKind.Number||!issued.TryGetInt64(out long stamp)||stamp<now-10_000||stamp>now+10_000)return null;
            return new(nonce.GetString()!,q.GetString()!);
        }catch(Exception x)when(x is JsonException or DecoderFallbackException){return null;}
    }
    public static byte[] Reply(string id,ContactResult result){
        object response=result.Status=="ok"?
            new {v=1,id,status="ok",rows=(result.Contacts??[]).Select(row=>new {name=row.Name,maskedPhone=row.Mask}).ToArray()}:
            new {v=1,id,status=result.Status=="disabled"?"denied":result.Status=="invalid"?"denied":result.Status,rows=Array.Empty<object>()};
        var data=JsonSerializer.SerializeToUtf8Bytes(response);
        if(data.Length>MaxResponse)data=JsonSerializer.SerializeToUtf8Bytes(new {v=1,id,status="unavailable",rows=Array.Empty<object>()});
        byte[] packet=new byte[4+data.Length];BinaryPrimitives.WriteInt32LittleEndian(packet,data.Length);data.CopyTo(packet,4);
        return packet;
    }
}

