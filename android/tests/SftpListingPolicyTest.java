package dev.ruve.media;
final class SftpListingPolicyTest {
    public static void main(String[] args){
        int count=0;
        for(String path:new String[]{"/","/Approved","/Approved/Nested",null})
            for(boolean folder:new boolean[]{true,false})
                for(boolean file:new boolean[]{true,false}){
                    boolean expected = path!=null && (folder&&!file || file&&!folder&&!path.equals("/"));
                    if(SftpListingPolicy.visibleKind(path,folder,file)!=expected)throw new AssertionError();
                    count++;
                }
        System.out.println(count+" SFTP view policy checks passed (no connection/file I/O).");
    }
}
