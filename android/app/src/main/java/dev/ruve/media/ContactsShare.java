package dev.ruve.media;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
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
        volatile List<LocalContacts.Row> selected;
        volatile String lease;
        volatile long expires;
        String lastRequestId;
        Sharing(Connection c,List<LocalContacts.Row> rows) { peer=c; selected=rows; }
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
        if (!input.startsWith(route + "|") || input.length() > 4096) return;
        try {
            JSONArray supplied = new JSONArray(input.substring(route.length()+1));
            if (supplied.length()==0 || supplied.length()>LocalContacts.LIMIT) return;
            List<LocalContacts.Row> selected = new ArrayList<>();
            for (int n=0; n<supplied.length(); n++) {
                JSONObject value = supplied.getJSONObject(n);
                if (value.length()!=2 || !(value.opt("name") instanceof String name)
                        || !(value.opt("mask") instanceof String mask)) return;
                var candidate = new LocalContacts.Row(name, mask);
                if (!ContactsWire.row(candidate)) return;
                if (!selected.contains(candidate)) selected.add(candidate);
            }
            sharing = new Sharing(peer, Collections.unmodifiableList(selected));
            note = "Подтвердите запрос в окне контактов на ПК.";
            main.post(tick);
            changed.run();
        } catch (Exception invalid) {
            // The wire state never receives unverified identifiers or fields.
        }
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
                    JSONObject reply = s.peer.contacts("open",body("nonce",s.nonce),()->valid(s));
                    version(reply);
                    Object state = reply.opt("status");
                    if ("disabled".equals(state)||"denied".equals(state)) finish = DISABLED;
                    else if ("ready".equals(state)) {
                        if (reply.length()!=4 || !(reply.opt("leaseId") instanceof String id) || !ContactsWire.id(id))
                            throw new IllegalArgumentException();
                        int ttl = integer(reply, "ttlMs");
                        if (!ContactsWire.fresh(sent,SystemClock.elapsedRealtime(),ttl,ContactsWire.LEASE_MS))
                            throw new IllegalArgumentException();
                        s.expires = sent + ttl;
                        s.lease = id;
                        if (sharing != s) { cancel(s.peer,"leaseId",id); return; }
                        status = "Поиск по выбранным контактам доступен на ПК.";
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
                        for (LocalContacts.Row result : ContactsWire.match(text,s.selected)) {
                            rows.put(new JSONObject().put("name",result.alias()).put("mask",result.mask()));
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

    private void stop(String message) {
        Sharing old = sharing;
        sharing = null;
        main.removeCallbacks(tick);
        note = message;
        if (old != null) {
            old.selected = null;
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
