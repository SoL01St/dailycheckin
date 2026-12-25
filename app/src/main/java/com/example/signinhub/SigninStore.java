package io.github.sol01st.dailycheckin;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 签到记录存储（SQLite）。
 *
 * 每次签到落一条记录：站点、结果、余额变化、时间。
 * 签到记录页按时间倒序展示，并汇总每个站点最近一次的状态。
 */
public class SigninStore extends SQLiteOpenHelper {
    private static final String DB = "signin_log.db";
    private static final int VER = 1;
    private static final String T = "logs";

    public SigninStore(Context c) {
        super(c, DB, null, VER);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE " + T + " ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "host TEXT,"
                + "name TEXT,"
                + "status TEXT,"
                + "balance REAL,"        // 签到后余额，-1 表示未知
                + "delta REAL,"          // 本次增加，-1 表示未知
                + "detail TEXT,"         // 服务端返回的原始消息
                + "ts INTEGER)");        // 毫秒时间戳
        db.execSQL("CREATE INDEX idx_ts ON " + T + "(ts DESC)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldV, int newV) {
        // 不删表：签到记录是用户数据，升级必须保留。
        // 未来如需改表结构，在这里做增量迁移（ALTER TABLE ADD COLUMN ...）。
    }

    /** 一条签到记录。 */
    public static class Entry {
        public long id;
        public String host;
        public String name;
        public String status;   // SUCCESS / ALREADY / EXPIRED / NO_TOKEN / FAIL
        public double balance;  // 签到后余额，<0 未知
        public double delta;    // 本次增加，<0 未知
        public String detail;
        public long ts;
    }

    /** 写一条记录。 */
    public void add(String host, String name, String status,
                    double balance, double delta, String detail) {
        ContentValues v = new ContentValues();
        v.put("host", host);
        v.put("name", name);
        v.put("status", status);
        v.put("balance", balance);
        v.put("delta", delta);
        v.put("detail", detail == null ? "" : detail);
        v.put("ts", System.currentTimeMillis());
        try {
            getWritableDatabase().insert(T, null, v);
        } catch (Throwable ignored) {}
        prune(90);
    }

    /** 只保留最近 keepDays 天的记录，避免数据库无限增长。 */
    private void prune(int keepDays) {
        try {
            getWritableDatabase().delete(T, "ts < ?",
                    new String[]{String.valueOf(System.currentTimeMillis() - keepDays * 86400000L)});
        } catch (Throwable ignored) {}
    }

    /** 删除一条记录。 */
    public void delete(long id) {
        try {
            getWritableDatabase().delete(T, "id=?", new String[]{String.valueOf(id)});
        } catch (Throwable ignored) {}
    }

    /** 按时间倒序读取记录。 */
    public List<Entry> recent(int limit) {
        return recent(limit, false);
    }

    /**
     * 按时间倒序读取记录。
     *
     * @param onlyFailed true 时只返回非成功记录（失败/登录失效/地区不可用）
     */
    public List<Entry> recent(int limit, boolean onlyFailed) {
        List<Entry> out = new ArrayList<>();
        Cursor c = null;
        try {
            String selection = onlyFailed ? "status NOT IN ('SUCCESS','ALREADY')" : null;
            c = getReadableDatabase().query(T, null, selection, null, null, null,
                    "ts DESC", String.valueOf(limit));
            while (c.moveToNext()) {
                Entry e = new Entry();
                e.id = c.getLong(c.getColumnIndexOrThrow("id"));
                e.host = c.getString(c.getColumnIndexOrThrow("host"));
                e.name = c.getString(c.getColumnIndexOrThrow("name"));
                e.status = c.getString(c.getColumnIndexOrThrow("status"));
                e.balance = c.getDouble(c.getColumnIndexOrThrow("balance"));
                e.delta = c.getDouble(c.getColumnIndexOrThrow("delta"));
                e.detail = c.getString(c.getColumnIndexOrThrow("detail"));
                e.ts = c.getLong(c.getColumnIndexOrThrow("ts"));
                out.add(e);
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    /** 今天是否已有成功或「今日已签」记录（失败/未登录不算）。 */
    public Entry successfulToday(String host) {
        Cursor c = null;
        try {
            c = getReadableDatabase().query(T, null,
                    "host=? AND ts>=? AND status IN (?,?)",
                    new String[]{host, String.valueOf(todayStart()), "SUCCESS", "ALREADY"},
                    null, null, "ts DESC", "1");
            if (c.moveToNext()) {
                Entry e = new Entry();
                e.host = c.getString(c.getColumnIndexOrThrow("host"));
                e.name = c.getString(c.getColumnIndexOrThrow("name"));
                e.status = c.getString(c.getColumnIndexOrThrow("status"));
                e.balance = c.getDouble(c.getColumnIndexOrThrow("balance"));
                e.delta = c.getDouble(c.getColumnIndexOrThrow("delta"));
                e.detail = c.getString(c.getColumnIndexOrThrow("detail"));
                e.ts = c.getLong(c.getColumnIndexOrThrow("ts"));
                return e;
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    /** 某个站点最近一条成功/已签记录（用于首页显示状态）。 */
    public Entry latest(String host) {
        Cursor c = null;
        try {
            c = getReadableDatabase().query(T, null, "host=? AND ts>=?",
                    new String[]{host, String.valueOf(todayStart())},
                    null, null, "ts DESC", "1");
            if (c.moveToNext()) {
                Entry e = new Entry();
                e.host = c.getString(c.getColumnIndexOrThrow("host"));
                e.name = c.getString(c.getColumnIndexOrThrow("name"));
                e.status = c.getString(c.getColumnIndexOrThrow("status"));
                e.balance = c.getDouble(c.getColumnIndexOrThrow("balance"));
                e.delta = c.getDouble(c.getColumnIndexOrThrow("delta"));
                e.detail = c.getString(c.getColumnIndexOrThrow("detail"));
                e.ts = c.getLong(c.getColumnIndexOrThrow("ts"));
                return e;
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    /** 今天每个站点最新一条记录（key=host，没有记录的站点不出现在结果里）。 */
    public java.util.Map<String, Entry> todayStates(java.util.List<String> hosts) {
        java.util.Map<String, Entry> out = new java.util.HashMap<>();
        if (hosts == null) return out;
        for (String host : hosts) {
            Entry e = latest(host);
            if (e != null) out.put(host, e);
        }
        return out;
    }

    /**
     * 连续签到天数。
     *
     * 从今天开始往前数，每天至少有一条成功/已签记录算一天；
     * 今天还没有记录时从昨天开始数，避免早上打开就显示 0 天。
     */
    public int streak() {
        java.util.Set<String> days = new java.util.HashSet<>();
        Cursor c = null;
        try {
            c = getReadableDatabase().rawQuery(
                    "SELECT DISTINCT date(ts/1000,'unixepoch','localtime') d FROM " + T
                            + " WHERE status IN ('SUCCESS','ALREADY') ORDER BY d DESC", null);
            while (c.moveToNext()) {
                String d = c.getString(0);
                if (d != null) days.add(d);
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        if (days.isEmpty()) return 0;
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        java.util.Calendar cal = java.util.Calendar.getInstance();
        if (!days.contains(fmt.format(cal.getTime()))) {
            cal.add(java.util.Calendar.DAY_OF_YEAR, -1);
            if (!days.contains(fmt.format(cal.getTime()))) return 0;
        }
        int n = 0;
        for (int i = 0; i < 400; i++) {
            if (!days.contains(fmt.format(cal.getTime()))) break;
            n++;
            cal.add(java.util.Calendar.DAY_OF_YEAR, -1);
        }
        return n;
    }

    /**
     * 近若干天的到账收益（只累加正的 delta），key=yyyy-MM-dd，含没有任何收益的日子（值为 0）。
     */
    public java.util.LinkedHashMap<String, Double> dailyGains(int days) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        java.util.LinkedHashMap<String, Double> out = new java.util.LinkedHashMap<>();
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.add(java.util.Calendar.DAY_OF_YEAR, -(days - 1));
        for (int i = 0; i < days; i++) {
            out.put(fmt.format(cal.getTime()), 0.0);
            cal.add(java.util.Calendar.DAY_OF_YEAR, 1);
        }
        Cursor c = null;
        try {
            long from = todayStart() - (long) (days - 1) * 86400000L;
            c = getReadableDatabase().rawQuery(
                    "SELECT date(ts/1000,'unixepoch','localtime') d, SUM(delta) s FROM " + T
                            + " WHERE ts>=? AND delta>0 GROUP BY d", new String[]{String.valueOf(from)});
            while (c.moveToNext()) {
                String d = c.getString(0);
                if (d != null && out.containsKey(d)) out.put(d, c.getDouble(1));
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) c.close();
        }
        return out;
    }

    /** 今天最新一条是纯失败（不含登录失效，重试对失效站点没用）的站点。 */
    public java.util.List<String> failedHostsToday(java.util.List<String> hosts) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (hosts == null) return out;
        for (String host : hosts) {
            Entry e = latest(host);
            if (e == null) continue;
            if ("FAIL".equals(e.status)) out.add(host);
        }
        return out;
    }

    /** 今天 0 点。 */
    public static long todayStart() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    public static String fmtTime(long ts) {
        return new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
                .format(new Date(ts));
    }
}
