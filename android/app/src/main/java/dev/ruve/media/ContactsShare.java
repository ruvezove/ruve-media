package dev.ruve.media;

import android.content.Context;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class ContactsShare implements AutoCloseable {
    private static final String DISABLED = "Поиск на ПК выключен или недоступен.";
    private final Context context;
    private final Runnable changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final Runnable tick = this::poll;
    private Connection peer;
    private String route = "", note = "";
    private boolean visible, active, closed;
    private volatile Sharing sharing;

    private static final class Sharing {
        final Connection peer;
        final String nonce = UUID.randomUUID().toString().replace("-", "");
        final long started = SystemClock.elapsedRealtime();
        final CancellationSignal lookup = new CancellationSignal();
        volatile String lease;
        volatile long expires;
        String lastRequestId;
        boolean legacy;
        Sharing(Connection c) { peer=c; }
    }

    ContactsShare(Context ctx,Runnable notify) { context = ctx.getApplicationContext(); changed = notify; }

    private boolean ready() { return !closed && active && peer != null && peer.bluetooth == null && peer.token != null; }

    void configure(Connection p,String stamp,boolean active) {
        if (peer != p || !route.equals(stamp) || this.active != active) {
            stop("");
            peer = p;
            route = stamp;
            this.active = active;
        }
        if (sharing != null && !PersonalContacts.allowed(context)) stop("Доступ к контактам закрыт.");
    }

    void open(boolean show) {
        if (visible == show) return;
        visible = show;
        if (!show) stop("");
        changed.run();
    }

    void pause() {
        active = false;
        stop("");
    }

    void command(String action,String input) {
        if ("contacts-stop".equals(action)) {
            stop("Доступ закрыт.");
            changed.run();
            return;
        }
        if (!visible || !ready() || sharing != null || !PersonalContacts.allowed(context)) return;
        if (!"contacts-share".equals(action) || route.isBlank() || !route.equals(input)) return;
        sharing = new Sharing(peer);
        note = "Подтвердите поиск по всем личным контактам на ПК.";
        main.post(tick);
        changed.run();
    }

    private boolean valid(Sharing s) {
        if (sharing != s || !PersonalContacts.allowed(context)) return false;
        long now = SystemClock.elapsedRealtime();
        return s.lease == null ? ContactsWire.fresh(s.started,now,ContactsWire.OPEN_MS,ContactsWire.OPEN_MS) : now < s.expires;
    }

    private void poll() {
        Sharing s = sharing;
        if (s == null) return;
        if (!valid(s)) {
            stop("Доступ закрыт или время истекло.");
            changed.run();
            return;
        }
        net.execute(() -> {
            String finish = null;
            String status = null;
            try {
                if (!valid(s)) throw new IllegalStateException();
                if (s.lease == null) {
                    long sent = SystemClock.elapsedRealtime();
                    JSONObject reply;
                    try {
                        JSONObject open=body("nonce",s.nonce);
                        if (!s.legacy) open.put("syncV",1);
                        reply=s.peer.contacts("open",open,()->valid(s));
                    } catch (Connection.Response unsupported) {
                        if (s.legacy || unsupported.status!=400 || !valid(s)) throw unsupported;
                        s.legacy=true;
                        reply=s.peer.contacts("open",body("nonce",s.nonce),()->valid(s));
                    }
                    version(reply);
                    Object state = reply.opt("status");
                    if ("disabled".equals(state)||"denied".equals(state)) finish = DISABLED;
                    else if ("ready".equals(state)) {
                        boolean sync = reply.has("syncV");
                        if (sync && s.legacy) throw new IllegalArgumentException();
                        if ((sync ? reply.length()!=5 || integer(reply,"syncV")!=1 : reply.length()!=4) || !(reply.opt("leaseId") instanceof String id) || !ContactsWire.id(id))
                            throw new IllegalArgumentException();
                        int ttl = integer(reply, "ttlMs");
                        if (!ContactsWire.fresh(sent,SystemClock.elapsedRealtime(),ttl,ContactsWire.LEASE_MS))
                            throw new IllegalArgumentException();
                        s.expires = sent + ttl;
                        s.lease = id;
                        if (sharing != s) { cancel(s.peer,"leaseId",id); return; }
                        if (sync) {
                            sendSnapshot(s);
                            status = "Контакты синхронизированы для этого сеанса. При закрытии они удалятся с ПК.";
                        } else {
                            status = "Этот мост поддерживает только поиск по всей книге. Для синхронизации обновите мост.";
                        }
                    } else if (!"pending".equals(state)||reply.length()!=2) throw new IllegalArgumentException();
                } else {
                    long sent = SystemClock.elapsedRealtime();
                    JSONObject reply = s.peer.contacts("poll",body("leaseId",s.lease),()->valid(s));
                    version(reply);
                    if (reply.length()!=2 || !reply.has("query")) throw new IllegalArgumentException();
                    if (!reply.isNull("query")) {
                        JSONObject q = reply.getJSONObject("query");
                        int ttl = integer(q,"ttlMs");
                        if (q.length()!=3 || !(q.opt("requestId") instanceof String id) || !ContactsWire.id(id)
                                || Objects.equals(s.lastRequestId,id)
                                || !(q.opt("query") instanceof String text) || ContactsWire.query(text)==null
                                || !ContactsWire.fresh(sent,SystemClock.elapsedRealtime(),ttl,ContactsWire.QUERY_MS))
                            throw new IllegalArgumentException();
                        s.lastRequestId=id;
                        JSONArray rows = new JSONArray();
                        for (LocalContacts.Row result : PersonalContacts.search(context, text, s.lookup,
                                ()->sharing==s && SystemClock.elapsedRealtime()<s.expires
                                        && ContactsWire.fresh(sent,SystemClock.elapsedRealtime(),ttl,ContactsWire.QUERY_MS))) {
                            rows.put(new JSONObject().put("name",result.alias()).put("mask",result.mask() == null ? JSONObject.NULL : result.mask()));
                        }
                        if (!valid(s) || !ContactsWire.fresh(sent,SystemClock.elapsedRealtime(),ttl,ContactsWire.QUERY_MS))
                            throw new IllegalStateException();
                        JSONObject accepted = s.peer.contacts("answer",body("leaseId",s.lease).put("requestId",id).put("rows",rows),
                                ()->valid(s)&&ContactsWire.fresh(sent,SystemClock.elapsedRealtime(),ttl,ContactsWire.QUERY_MS));
                        version(accepted);
                        if (accepted.length()!=2 || !Boolean.TRUE.equals(accepted.opt("accepted")))
                            throw new IllegalArgumentException();
                    }
                }
            } catch (ContactsBook.Overflow many) {
                finish = "Больше 5000 контактов. Книга не передана.";
            } catch (Exception stale) {
                finish = "Сеанс закрыт или ПК не подтвердил запрос.";
            }
            String ended=finish, updated=status;
            main.post(()->{
                if (sharing != s) return;
                if (ended != null) stop(ended);
                else {
                    if (updated != null) note=updated;
                    main.postDelayed(tick,ContactsWire.INTERVAL_MS);
                }
                changed.run();
            });
        });
    }

    private void sendSnapshot(Sharing s) throws Exception {
        var records = PersonalContacts.snapshot(context, s.lookup,
                ()->sharing==s && SystemClock.elapsedRealtime()<s.expires);
        for (int offset=0;;) {
            if (!valid(s)) throw new IllegalStateException();
            int end=Math.min(offset+ContactsBook.CHUNK,records.size());
            boolean last=end==records.size();
            JSONArray batch=new JSONArray();
            for (int i=offset;i<end;i++) {
                var row=records.get(i);
                batch.put(new JSONObject().put("name",row.alias()).put("mask",row.mask()==null ? JSONObject.NULL : row.mask()));
            }
            JSONObject result=s.peer.contacts("sync",body("leaseId",s.lease).put("offset",offset)
                    .put("last",last).put("rows",batch),()->valid(s));
            version(result);
            if (result.length()!=2 || !Boolean.TRUE.equals(result.opt("accepted")) || !valid(s))
                throw new IllegalStateException();
            if (last) return;
            offset=end;
        }
    }

    private void stop(String message) {
        Sharing old = sharing;
        sharing = null;
        main.removeCallbacks(tick);
        note = message;
        if (old != null) {
            old.lookup.cancel();
            String lease = old.lease;
            cancel(old.peer,lease == null ? "nonce" : "leaseId",lease == null ? old.nonce : lease);
        }
    }

    private void cancel(Connection peer,String key,String id) {
        if (net.isShutdown()) return;
        try { net.execute(()->{try{peer.contacts("close",body(key,id),()->true);}catch(Exception ignored){}}); }
        catch (RuntimeException alreadyClosed) { /* Expiry is also enforced by the bridge. */ }
    }

    private static JSONObject body(String key,String value) throws Exception {
        return new JSONObject().put("v",1).put(key,value);
    }

    private static int integer(JSONObject input,String key) {
        if (!(input.opt(key) instanceof Integer value)) throw new IllegalArgumentException();
        return value;
    }

    private static void version(JSONObject input) {
        if (integer(input,"v")!=1) throw new IllegalArgumentException();
    }

    void state(JSONObject out) throws org.json.JSONException {
        out.put("contactsRemoteReady",ready()).put("contactsSharing",sharing!=null).put("contactsShareStatus",note);
    }

    @Override public void close() { closed=true; stop(""); net.shutdown(); }
}
