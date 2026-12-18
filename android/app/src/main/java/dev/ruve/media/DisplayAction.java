package dev.ruve.media;

/** Display power is a PC-wide action and does not depend on the current media session. */
final class DisplayAction {
    enum State { CHECKING, OFFLINE, UNAVAILABLE, READY, PENDING }
    static State state(boolean online,boolean disconnected,boolean supported,boolean pending){
        if(!online)return disconnected?State.OFFLINE:State.CHECKING;
        if(!supported)return State.UNAVAILABLE;
        return pending?State.PENDING:State.READY;
    }
    private DisplayAction(){}
}
