namespace Ruve.Media;

[Flags]
public enum BulkPermission
{
    None=0,Presentation=1,Wallpaper=2,Clipboard=4,Files=8,Yasb=16,Monitor=32,FindPhone=64,Contacts=128,Notices=256
}
public sealed record BulkPermissionPlan(long Revision,string Peer,BulkPermission Available,BulkPermission Enabled)
{
    internal object? Scope {get;init;}
    public BulkPermission Pending=>Available&~Enabled;
}
public enum BulkPermissionResult {Applied,Unchanged,Cancelled,Stale,Unavailable}

