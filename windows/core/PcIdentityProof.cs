using System.Security.Cryptography;
using System.Text;

namespace Ruve.Media;

// Installation key is supplied by Windows from current-user DPAPI settings. This
// certificate-specific proof is delivered only in authenticated state, not probe/QR.
public sealed record PcIdentityProof(string Key,string Signature)
{
    static byte[] Challenge(string pin){
        if(pin is not {Length:64}||!pin.All(char.IsAsciiHexDigit))throw new ArgumentException("Invalid pinned leaf fingerprint");
        return Encoding.ASCII.GetBytes("Ruve Media PC Identity v1"+(char)10+pin.ToUpperInvariant());
    }
    public static PcIdentityProof Sign(RSA key,string pin)=>new(Convert.ToBase64String(key.ExportSubjectPublicKeyInfo()),
        Convert.ToBase64String(key.SignData(Challenge(pin),HashAlgorithmName.SHA256,RSASignaturePadding.Pkcs1)));
    public bool Matches(string pinnedLeaf){
        try{
            using var key=RSA.Create();
            var encoded=Convert.FromBase64String(Key);
            key.ImportSubjectPublicKeyInfo(encoded,out int consumed);
            return key.KeySize==2048&&consumed==encoded.Length&&key.VerifyData(Challenge(pinnedLeaf),Convert.FromBase64String(Signature),
                HashAlgorithmName.SHA256,RSASignaturePadding.Pkcs1);
        }catch(Exception e)when(e is ArgumentException or FormatException or CryptographicException){return false;}
    }
}
