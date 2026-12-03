package com.lgns.manager;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import com.lgns.model.CollectPayerItem;
import com.lgns.model.PayerItem;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 盟主令管理数据层：mandate_payer_entry（盟主令支付方）与 mandate_receiver_entry（盟主令接收方）的唯一入口。
 *
 * <p>批量盟主令 = 多个支付方把自己持有的 ChampionMandate NFT 转给唯一的主接收方（transferFrom）。
 * 与归集同构但<b>没有阈值概念</b>（盟主令是按枚整体转出，不是「超出阈值部分」），故本类不引入
 * threshold 相关键与方法。支付方模型复用 {@link CollectPayerItem}（带 key_id 引用），
 * 接收方模型复用 {@link PayerItem}（cipherText 恒空）。</p>
 *
 * <p>导入私钥只快照编号/分组/地址，不复制密文——执行 transferFrom 时再按 key_id 现取私钥解密，
 * 保证密码始终只有私钥管理那一份。分组沿用私钥记录快照，与归集支付方导入同口径。</p>
 */
public class MandateBookManager {

    // region 常量

    /** 盟主令支付方表名 */
    private static final String T_PAYER = AppLogDbHelper.TABLE_MANDATE_PAYER;
    /** 盟主令接收方表名 */
    private static final String T_RECEIVER = AppLogDbHelper.TABLE_MANDATE_RECEIVER;
    /** 元数据键：当前主接收方 id */
    private static final String META_RECEIVER_MASTER = "mandate_receiver_master_id";

    /** 应用上下文（只用于拿 DB，不持有 Activity） */
    private final Context ctx;
    /** 数据访问层：两张表的读写都走它 */
    private final AppLogDbHelper db;

    // endregion

    // region 构造

    /** 构造：只持有 ApplicationContext + 单例 DB 句柄，传 Activity 会泄漏 */
    public MandateBookManager(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.db = AppLogDbHelper.getInstance(ctx);
    }

    /** 数据库 NULL 统一转成空串，避免上层到处判 null */
    private static String nz(String s) {
        return s == null ? "" : s;
    }

    // endregion

    // region 盟主令支付方

    /** 读全部盟主令支付方，按 sort_order 升序 */
    public List<CollectPayerItem> loadPayerList() {
        List<CollectPayerItem> list = new ArrayList<>();
        Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT _id,key_id,custom_code,group_no,address,enabled,sort_order FROM " + T_PAYER
                        + " ORDER BY sort_order ASC, _id ASC", null);
        try {
            while (c.moveToNext()) {
                list.add(readPayer(c));
            }
        } finally {
            c.close();
        }
        return list;
    }

    /** 游标 → 模型（列顺序需与 SELECT 一致） */
    private CollectPayerItem readPayer(Cursor c) {
        CollectPayerItem it = new CollectPayerItem();
        it.id = c.getLong(0);
        it.keyId = c.getLong(1);
        it.customCode = nz(c.getString(2));
        it.groupNo = nz(c.getString(3));
        it.address = nz(c.getString(4));
        it.enabled = c.getInt(5) == 1;
        it.sortOrder = c.getInt(6);
        return it;
    }

    /** 该私钥是否已导入过盟主令支付方 */
    public boolean mandatePayerKeyExists(long keyId) {
        Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT COUNT(1) FROM " + T_PAYER + " WHERE key_id=?",
                new String[]{String.valueOf(keyId)});
        try {
            return c.moveToFirst() && c.getInt(0) > 0;
        } finally {
            c.close();
        }
    }

    /** 下一个盟主令支付方排序值 = 当前最大值 + 1 */
    private int nextPayerSortOrder() {
        Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT IFNULL(MAX(sort_order),-1)+1 FROM " + T_PAYER, null);
        try {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } finally {
            c.close();
        }
    }

    /**
     * 从私钥管理导入盟主令支付方：按 key_id 去重，已导入的私钥自动跳过。
     *
     * <p>只快照编号/分组/地址三个展示字段，分组沿用私钥记录（与归集支付方导入同口径），
     * 不复制密文——执行 transferFrom 时再按 key_id 现取私钥记录解密。</p>
     *
     * @return 实际导入条数（0 表示全部已导入或传空）
     */
    public int importFromKeys(List<KeyStoreManager.KeyEntry> keys) {
        if (keys == null || keys.isEmpty()) return 0;
        SQLiteDatabase w = db.getWritableDatabase();
        int imported = 0;
        w.beginTransaction();
        try {
            for (KeyStoreManager.KeyEntry k : keys) {
                if (k == null || k.id <= 0) continue;
                if (mandatePayerKeyExists(k.id)) continue;   // 同一把私钥只进一次
                ContentValues v = new ContentValues();
                v.put("key_id", k.id);
                v.put("custom_code", nz(k.customCode).trim());
                v.put("group_no", nz(k.groupNo));
                v.put("address", k.address == null ? "" : k.address.toLowerCase(Locale.ROOT));
                v.put("enabled", 1);
                v.put("sort_order", nextPayerSortOrder());
                v.put("created_at", System.currentTimeMillis());
                if (w.insert(T_PAYER, null, v) > 0) imported++;
            }
            w.setTransactionSuccessful();
        } finally {
            w.endTransaction();
        }
        return imported;
    }

    /** 只改编号与分组，不动引用与启用状态 */
    public void updatePayerMeta(long id, String code, String groupNo) {
        ContentValues v = new ContentValues();
        v.put("custom_code", nz(code).trim());
        v.put("group_no", nz(groupNo));
        db.getWritableDatabase().update(T_PAYER, v, "_id=?", new String[]{String.valueOf(id)});
    }

    /** 只改启用状态：批量盟主令只会用到启用行 */
    public void setPayerEnabled(long id, boolean enabled) {
        ContentValues v = new ContentValues();
        v.put("enabled", enabled ? 1 : 0);
        db.getWritableDatabase().update(T_PAYER, v, "_id=?", new String[]{String.valueOf(id)});
    }

    /** 删盟主令支付方：只断引用，绝不动私钥管理里的原记录 */
    public void deletePayer(long id) {
        db.getWritableDatabase().delete(T_PAYER, "_id=?", new String[]{String.valueOf(id)});
    }

    /** 拖拽后整体写回排序：事务内按下标逐条 update */
    public void savePayerSortOrder(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        SQLiteDatabase w = db.getWritableDatabase();
        w.beginTransaction();
        try {
            for (int i = 0; i < ids.size(); i++) {
                ContentValues v = new ContentValues();
                v.put("sort_order", i);
                w.update(T_PAYER, v, "_id=?", new String[]{String.valueOf(ids.get(i))});
            }
            w.setTransactionSuccessful();
        } finally {
            w.endTransaction();
        }
    }

    // endregion

    // region 盟主令接收方

    /** 读全部盟主令接收方，按 sort_order 升序；模型复用 {@link PayerItem}（cipherText 恒空） */
    public List<PayerItem> loadReceiverList() {
        List<PayerItem> list = new ArrayList<>();
        Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT _id,custom_code,group_no,address,enabled,sort_order FROM " + T_RECEIVER
                        + " ORDER BY sort_order ASC, _id ASC", null);
        try {
            while (c.moveToNext()) {
                list.add(readReceiver(c));
            }
        } finally {
            c.close();
        }
        return list;
    }

    /** 游标 → 模型（列顺序需与 SELECT 一致） */
    private PayerItem readReceiver(Cursor c) {
        PayerItem it = new PayerItem();
        it.id = c.getLong(0);
        it.customCode = nz(c.getString(1));
        it.groupNo = nz(c.getString(2));
        it.cipherText = "";   // 盟主令接收方只收 NFT，永远没有密文
        it.address = nz(c.getString(3));
        it.enabled = c.getInt(4) == 1;
        it.sortOrder = c.getInt(5);
        return it;
    }

    /** 按 id 查盟主令接收方；不存在返回 null */
    public PayerItem findReceiver(long id) {
        Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT _id,custom_code,group_no,address,enabled,sort_order FROM " + T_RECEIVER
                        + " WHERE _id=?", new String[]{String.valueOf(id)});
        try {
            return c.moveToFirst() ? readReceiver(c) : null;
        } finally {
            c.close();
        }
    }

    /** 接收方地址是否重复（忽略大小写，excludeId 用于编辑时排除自身） */
    public boolean mandateReceiverExists(String address, long excludeId) {
        Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT COUNT(1) FROM " + T_RECEIVER + " WHERE LOWER(address)=? AND _id<>?",
                new String[]{nz(address).toLowerCase(Locale.ROOT), String.valueOf(excludeId)});
        try {
            return c.moveToFirst() && c.getInt(0) > 0;
        } finally {
            c.close();
        }
    }

    /** 下一个盟主令接收方排序值 = 当前最大值 + 1 */
    private int nextReceiverSortOrder() {
        Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT IFNULL(MAX(sort_order),-1)+1 FROM " + T_RECEIVER, null);
        try {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } finally {
            c.close();
        }
    }

    /** 新增盟主令接收方：地址严格校验 + 全局去重；第一条自动成为主接收方 */
    public PayerItem addReceiver(String code, String groupNo, String rawAddress) throws Exception {
        String addr = nz(rawAddress).trim();
        if (!AddressBookManager.isValidAddress(addr)) throw new Exception("地址格式错误：需 0x 开头的 40 位十六进制");
        addr = addr.toLowerCase(Locale.ROOT);
        if (mandateReceiverExists(addr, -1)) throw new Exception("该地址已存在接收方列表");

        ContentValues v = new ContentValues();
        v.put("custom_code", nz(code).trim());
        v.put("group_no", nz(groupNo));
        v.put("address", addr);
        v.put("enabled", 1);
        v.put("sort_order", nextReceiverSortOrder());
        v.put("created", System.currentTimeMillis());
        long id = db.getWritableDatabase().insert(T_RECEIVER, null, v);
        if (id <= 0) throw new Exception("保存失败，请重试");

        if (getReceiverMasterId() < 0) setReceiverMasterId(id);

        PayerItem item = new PayerItem();
        item.id = id;
        item.customCode = nz(code).trim();
        item.groupNo = nz(groupNo);
        item.cipherText = "";
        item.address = addr;
        item.enabled = true;
        return item;
    }

    /** 编辑接收方：改编号/分组/地址（地址仍查重），不动启用状态 */
    public void updateReceiver(long id, String code, String groupNo, String rawAddress) throws Exception {
        String addr = nz(rawAddress).trim();
        if (!AddressBookManager.isValidAddress(addr)) throw new Exception("地址格式错误：需 0x 开头的 40 位十六进制");
        addr = addr.toLowerCase(Locale.ROOT);
        if (mandateReceiverExists(addr, id)) throw new Exception("该地址已存在接收方列表");
        ContentValues v = new ContentValues();
        v.put("custom_code", nz(code).trim());
        v.put("group_no", nz(groupNo));
        v.put("address", addr);
        db.getWritableDatabase().update(T_RECEIVER, v, "_id=?", new String[]{String.valueOf(id)});
    }

    /** 只改启用状态 */
    public void setReceiverEnabled(long id, boolean enabled) {
        ContentValues v = new ContentValues();
        v.put("enabled", enabled ? 1 : 0);
        db.getWritableDatabase().update(T_RECEIVER, v, "_id=?", new String[]{String.valueOf(id)});
    }

    /** 删接收方；若删的正好是主接收方，同时把主号重置为 -1（不自动顺移给下一个） */
    public void deleteReceiver(long id) {
        db.getWritableDatabase().delete(T_RECEIVER, "_id=?", new String[]{String.valueOf(id)});
        if (getReceiverMasterId() == id) setReceiverMasterId(-1);
    }

    /** 拖拽后整体写回排序 */
    public void saveReceiverSortOrder(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        SQLiteDatabase w = db.getWritableDatabase();
        w.beginTransaction();
        try {
            for (int i = 0; i < ids.size(); i++) {
                ContentValues v = new ContentValues();
                v.put("sort_order", i);
                w.update(T_RECEIVER, v, "_id=?", new String[]{String.valueOf(ids.get(i))});
            }
            w.setTransactionSuccessful();
        } finally {
            w.endTransaction();
        }
    }

    /** 取主接收方 id；解析失败或未设置返回 -1 */
    public long getReceiverMasterId() {
        String raw = db.getMetaValue(META_RECEIVER_MASTER, "-1");
        try {
            return Long.parseLong(raw == null ? "-1" : raw.trim());
        } catch (Exception e) {
            return -1;
        }
    }

    /** 指定主接收方 id（传 -1 取消） */
    public void setReceiverMasterId(long id) {
        db.putMetaValue(META_RECEIVER_MASTER, String.valueOf(id));
    }

    /** 主接收方（唯一收款方）：优先取被指定的那条，找不到就回落到第一个启用行 */
    public PayerItem getReceiverMaster() {
        long id = getReceiverMasterId();
        if (id > 0) {
            PayerItem p = findReceiver(id);
            if (p != null) return p;
        }
        List<PayerItem> all = loadReceiverList();
        for (PayerItem p : all) {
            if (p.enabled) return p;
        }
        return all.isEmpty() ? null : all.get(0);
    }

    // endregion
}
