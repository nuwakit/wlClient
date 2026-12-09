package com.lgns.manager;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.util.List;
import java.util.Locale;

/**
 * 名单类数据层的公共骨架（阶段2：消除 Collect/Apprentice/Mandate/Address 四个 BookManager 的样板重复）。
 *
 * <p>这些名单表结构一致（{@code _id / custom_code / group_no / address / enabled / sort_order}，
 * 支付方/门徒侧另带 {@code key_id}），因此「排序写回、启用切换、按 id 删除、私钥/地址查重、
 * 主号 id 读写」这些方法体完全相同，只差表名与主号 meta 键。本类把它们下沉为 {@code protected}
 * 工具，子类保留各自的游标→模型读取与业务校验（地址格式、主号回落等），public 方法签名不变。</p>
 *
 * <p>注意：这里只做「同一张名单表」层面的通用 SQL，不涉及任何跨表业务，行为与下沉前逐字一致。</p>
 */
abstract class BaseBookManager {

    /** 数据访问层：各名单表的读写都走同一个 DB 单例 */
    protected final AppLogDbHelper db;

    protected BaseBookManager(Context ctx) {
        this.db = AppLogDbHelper.getInstance(ctx);
    }

    /** 数据库 NULL 统一转成空串，避免上层到处判 null */
    protected static String nz(String s) {
        return s == null ? "" : s;
    }

    /** 下一个排序值 = 当前 {@code MAX(sort_order)+1} */
    protected int nextSortOrder(String table) {
        Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT IFNULL(MAX(sort_order),-1)+1 FROM " + table, null);
        try {
            return c.moveToFirst() ? c.getInt(0) : 0;
        } finally {
            c.close();
        }
    }

    /** 拖拽后整体写回排序：事务内按下标逐条 update {@code sort_order} */
    protected void saveSortOrder(String table, List<Long> ids) {
        if (ids == null || ids.isEmpty()) return;
        SQLiteDatabase w = db.getWritableDatabase();
        w.beginTransaction();
        try {
            for (int i = 0; i < ids.size(); i++) {
                ContentValues v = new ContentValues();
                v.put("sort_order", i);
                w.update(table, v, "_id=?", new String[]{String.valueOf(ids.get(i))});
            }
            w.setTransactionSuccessful();
        } finally {
            w.endTransaction();
        }
    }

    /** 只改启用状态 */
    protected void setEnabled(String table, long id, boolean enabled) {
        ContentValues v = new ContentValues();
        v.put("enabled", enabled ? 1 : 0);
        db.getWritableDatabase().update(table, v, "_id=?", new String[]{String.valueOf(id)});
    }

    /** 只改编号与分组，不动引用与启用状态 */
    protected void updateMeta(String table, long id, String code, String groupNo) {
        ContentValues v = new ContentValues();
        v.put("custom_code", nz(code).trim());
        v.put("group_no", nz(groupNo));
        db.getWritableDatabase().update(table, v, "_id=?", new String[]{String.valueOf(id)});
    }

    /** 按 {@code _id} 删除一行 */
    protected void deleteById(String table, long id) {
        db.getWritableDatabase().delete(table, "_id=?", new String[]{String.valueOf(id)});
    }

    /** 该私钥 {@code key_id} 是否已在表中 */
    protected boolean keyExists(String table, long keyId) {
        Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT COUNT(1) FROM " + table + " WHERE key_id=?",
                new String[]{String.valueOf(keyId)});
        try {
            return c.moveToFirst() && c.getInt(0) > 0;
        } finally {
            c.close();
        }
    }

    /** 地址是否重复（忽略大小写；{@code excludeId} 用于编辑时排除自身） */
    protected boolean addressExists(String table, String address, long excludeId) {
        Cursor c = db.getReadableDatabase().rawQuery(
                "SELECT COUNT(1) FROM " + table + " WHERE LOWER(address)=? AND _id<>?",
                new String[]{nz(address).toLowerCase(Locale.ROOT), String.valueOf(excludeId)});
        try {
            return c.moveToFirst() && c.getInt(0) > 0;
        } finally {
            c.close();
        }
    }

    /** 取主号 id（meta 表存字符串）；解析失败或未设置返回 -1 */
    protected long getMetaMasterId(String metaKey) {
        String raw = db.getMetaValue(metaKey, "-1");
        try {
            return Long.parseLong(raw == null ? "-1" : raw.trim());
        } catch (Exception e) {
            return -1;
        }
    }

    /** 指定主号 id（传 -1 取消） */
    protected void putMetaMasterId(String metaKey, long id) {
        db.putMetaValue(metaKey, String.valueOf(id));
    }
}
