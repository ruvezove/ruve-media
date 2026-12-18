using Microsoft.Win32;
using System.Security.AccessControl;
using System.Security.Principal;

namespace Ruve.Media;
sealed class YasbRegistry : IYasbLocal
{
    const string Root=@"Software\RuveMedia\Integrations\YASB";
    static readonly SecurityIdentifier SystemSid=new(WellKnownSidType.LocalSystemSid,null);
    static SecurityIdentifier Own { get{using var identity=WindowsIdentity.GetCurrent();return identity.User??throw new UnauthorizedAccessException();} }
    public bool Arm(){
        try{
            using var user=RegistryKey.OpenBaseKey(RegistryHive.CurrentUser,RegistryView.Registry64);
            using var already=user.OpenSubKey(Root,true);
            if(already is not null)return Exact(already);
            var required=new RegistrySecurity();
            required.SetOwner(Own);
            required.SetAccessRuleProtection(isProtected:true,preserveInheritance:false);
            foreach(var id in new[]{Own,SystemSid})
                required.AddAccessRule(new RegistryAccessRule(id,RegistryRights.FullControl,
                    InheritanceFlags.None,PropagationFlags.None,AccessControlType.Allow));
            using var created=user.CreateSubKey(Root,RegistryKeyPermissionCheck.ReadWriteSubTree,RegistryOptions.None,required);
            return created is not null&&Exact(created);
        }catch(Exception e)when(e is UnauthorizedAccessException or IOException or System.Security.SecurityException){return false;}
    }
    static bool Exact(RegistryKey key){
        var policy=key.GetAccessControl(AccessControlSections.Owner|AccessControlSections.Access);
        if(!policy.AreAccessRulesProtected||policy.GetOwner(typeof(SecurityIdentifier)) is not SecurityIdentifier owner||owner!=Own)return false;
        var rules=policy.GetAccessRules(true,true,typeof(SecurityIdentifier)).Cast<RegistryAccessRule>().ToArray();
        if(rules.Length!=2)return false;
        var seen=new HashSet<SecurityIdentifier>();
        return rules.All(r=>r.IdentityReference is SecurityIdentifier id&&(id==owner||id==SystemSid)&&seen.Add(id)&&
            !r.IsInherited&&r.AccessControlType==AccessControlType.Allow&&r.RegistryRights==RegistryRights.FullControl&&
            r.InheritanceFlags==InheritanceFlags.None&&r.PropagationFlags==PropagationFlags.None);
    }
    public string? Read(string field){
        if(field is not ("powerCarouselRequest" or "powerCarouselState" or "powerCarouselAck"))return null;
        try{
            using var user=RegistryKey.OpenBaseKey(RegistryHive.CurrentUser,RegistryView.Registry64);
            using var key=user.OpenSubKey(Root,false);
            return key is not null&&Exact(key)&&key.GetValue(field,null,RegistryValueOptions.DoNotExpandEnvironmentNames) is string raw&&raw.Length<=512&&
                key.GetValueKind(field)==RegistryValueKind.String?raw:null;
        }catch(Exception e)when(e is UnauthorizedAccessException or IOException or System.Security.SecurityException){return null;}
    }
    public bool WriteRequest(string value){
        if(value.Length>512)return false;
        try{
            using var user=RegistryKey.OpenBaseKey(RegistryHive.CurrentUser,RegistryView.Registry64);
            using var key=user.OpenSubKey(Root,true);
            if(key is null||!Exact(key))return false;
            key.SetValue("powerCarouselRequest",value,RegistryValueKind.String);
            return true;
        }catch(Exception e)when(e is UnauthorizedAccessException or IOException or System.Security.SecurityException){return false;}
    }
    public void ClearIf(string request){
        try{
            using var user=RegistryKey.OpenBaseKey(RegistryHive.CurrentUser,RegistryView.Registry64);
            using var key=user.OpenSubKey(Root,true);
            if(key is not null&&Exact(key)&&Equals(key.GetValue("powerCarouselRequest"),request))
                key.DeleteValue("powerCarouselRequest",throwOnMissingValue:false);
        }catch(Exception e)when(e is UnauthorizedAccessException or IOException or System.Security.SecurityException){}
    }
}
