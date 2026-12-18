package dev.ruve.media;
final class ArtworkPolicy {
    enum Update { KEEP, SHOW, CLEAR }
    static Update update(String shownId,String currentId,boolean decoded) {
        if(currentId==null)return Update.CLEAR;
        if(currentId.equals(shownId))return Update.KEEP;
        return decoded?Update.SHOW:Update.CLEAR;
    }
}
