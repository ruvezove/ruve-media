package dev.ruve.media;
final class LocalSmsDraft {
    record Draft(String phone,String text) {}
    static Draft create(String raw,String text) {
        if(raw==null||raw.length()>32||text==null||text.length()>480)return null;
        String phone=raw.trim();
        if(!phone.matches("[+0-9 ()-]+"))return null;
        phone=phone.replace(" ", "").replace("(", "").replace(")", "").replace("-", "");
        if(!phone.matches("[+]?[0-9]{7,15}"))return null;
        for(int p=0;p<text.length();){
            int c=text.codePointAt(p);p+=Character.charCount(c);
            if(Character.isISOControl(c)&&c!='\n'||Character.getType(c)==Character.FORMAT||
                Character.getType(c)==Character.SURROGATE)return null;
        }
        return new Draft(phone,text);
    }
}

