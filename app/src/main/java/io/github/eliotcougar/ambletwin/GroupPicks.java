package io.github.eliotcougar.ambletwin;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

final class GroupPicks {
    static final String SEED = "group_pick_seed";
    static final String LOCKS = "group_picks";

    record Key(String intervalId, long startMillis) {}
    record Pick(Key key, LocationLibrary.Entry member) {}

    private final long seed;
    private final Map<Key, LocationLibrary.Entry> locks;

    GroupPicks(long seed, Map<Key, LocationLibrary.Entry> locks) {
        this.seed = seed;
        this.locks = new HashMap<>(locks);
    }

    static synchronized GroupPicks load(Context context) {
        var prefs = Place.preferences(context);
        if (!prefs.contains(SEED)) {
            prefs.edit().putLong(SEED, new SecureRandom().nextLong()).apply();
        }
        Map<Key, LocationLibrary.Entry> existing = new HashMap<>();
        try {
            JSONArray json = new JSONArray(prefs.getString(LOCKS, "[]"));
            for (int i = 0; i < json.length(); i++) {
                JSONObject item = json.getJSONObject(i);
                Key key = new Key(item.getString("interval"), item.getLong("start"));
                existing.put(key, new LocationLibrary.Entry(item.getString("member"),
                        LocationLibrary.readTarget(item.getJSONObject("target"))));
            }
        } catch (JSONException | IllegalArgumentException error) {
            Log.w("Ambletwin", "Could not read saved group picks", error);
        }
        return new GroupPicks(prefs.getLong(SEED, 0), existing);
    }

    Pick pick(String intervalId, Instant start, List<LocationLibrary.Entry> members) {
        return pick(intervalId, start, members, null, List.of(), 0);
    }

    Pick pick(String intervalId, Instant start, List<LocationLibrary.Entry> members, LocationLibrary.Group group,
              List<String> recent, long salt) {
        Key key = new Key(intervalId, start.toEpochMilli());
        LocationLibrary.Entry locked = locks.get(key);
        if (locked != null) {
            return new Pick(key, locked);
        }
        if (members.isEmpty()) {
            return null;
        }
        // A forecast and the service can compute the same pick without locking it before departure.
        long occurrence = seed ^ Long.rotateLeft(key.startMillis(), 17) ^ intervalId.hashCode();
        SplittableRandom random = new SplittableRandom(occurrence ^ salt);
        int index = group == null ? random.nextInt(members.size()) : group.choose(
                members.stream().map(LocationLibrary.Entry::id).collect(java.util.stream.Collectors.toList()), recent, random);
        return new Pick(key, members.get(index));
    }

    boolean hasLocks(String intervalId) {
        for (Key key : locks.keySet()) {
            if (key.intervalId().equals(intervalId)) {
                return true;
            }
        }
        return false;
    }

    void remember(Context context, List<Pick> picks, Instant now) {
        boolean changed = false;
        for (Pick pick : picks) {
            changed |= locks.putIfAbsent(pick.key(), pick.member()) == null;
        }
        if (!changed) {
            return;
        }
        // Keep picks long enough for the scheduler's held previous period and weekly lookback.
        long oldest = now.minus(16, ChronoUnit.DAYS).toEpochMilli();
        locks.keySet().removeIf(key -> key.startMillis() < oldest);
        JSONArray json = new JSONArray();
        try {
            for (var locked : locks.entrySet()) {
                json.put(new JSONObject().put("interval", locked.getKey().intervalId())
                        .put("start", locked.getKey().startMillis()).put("member", locked.getValue().id())
                        .put("target", LocationLibrary.encodeTarget(locked.getValue().target())));
            }
            if (!Place.preferences(context).edit().putString(LOCKS, json.toString()).commit()) {
                Log.w("Ambletwin", "Could not persist the locked group picks");
            }
        } catch (JSONException error) {
            Log.w("Ambletwin", "Could not save group picks", error);
        }
    }
}
