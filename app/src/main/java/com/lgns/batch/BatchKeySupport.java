package com.lgns.batch;

import com.lgns.manager.KeyStoreManager;
import com.lgns.util.Web3AndroidUtil;

import org.web3j.crypto.ECKeyPair;

import java.util.HashMap;
import java.util.Map;

/**
 * 批量「引用型」任务（归集 / 盟主令 / 拜师）逐账号解析私钥的公共段（阶段4）。
 *
 * <p>这三类任务都从各自的名单表读「key_id 引用」，执行前一次性把私钥表读进内存建索引，
 * 再对每一行做完全相同的三步校验——<b>私钥缺失 / 解密出错 / 导入快照地址与解密地址不符</b>；
 * 三种失败的处理与日志文案逐字一致（仅失败计数字段名不同）。把这段机械逻辑下沉到本类，
 * 既去重又不改任何链上业务：取 nonce、发交易、等回执、跳过判定仍留在各任务里。</p>
 *
 * <p>本类<b>不碰资金流向与链上调用</b>：失败计数交由调用方以 {@link Runnable} 传入
 * （各任务 Result 字段名不同：failed / failedAccounts），日志以 {@link Logger} 转发
 * （三任务各自定义了同签名的 LogCallback 接口，故此处用中立函数式接口桥接，可为 null）。</p>
 */
final class BatchKeySupport {

    private BatchKeySupport() { }

    /** 中立日志口：桥接各任务各自的 LogCallback；传 null 表示不输出。 */
    interface Logger {
        void log(String message);
    }

    /** 解析成功后的账号上下文：可直接用于签名的密钥对 + 由私钥推导出的真实地址。 */
    static final class Account {
        final ECKeyPair keyPair;
        final String fromAddr;

        Account(ECKeyPair keyPair, String fromAddr) {
            this.keyPair = keyPair;
            this.fromAddr = fromAddr;
        }
    }

    /** 一次性把私钥表读进内存建索引：逐号查库会让 N 个账号多 N 次 IO。 */
    static Map<Long, KeyStoreManager.KeyEntry> buildKeyMap(KeyStoreManager mgr) {
        Map<Long, KeyStoreManager.KeyEntry> keyMap = new HashMap<>();
        for (KeyStoreManager.KeyEntry k : mgr.loadKeyEntryList()) {
            keyMap.put(k.id, k);
        }
        return keyMap;
    }

    /**
     * 解析并校验单个引用行。私钥缺失 / 解密出错 / 地址串号三种情况各记一次失败
     * （回调 {@code onFail}）、按原文案打日志并返回 {@code null}，调用方据此 continue。
     *
     * <p>解密出的明文私钥在返回前即置空引用，全程不落盘、不外传。</p>
     *
     * @param keyId        行引用的私钥 id
     * @param keyPwd       私钥管理密码，用于解密引用到的密文；调用方负责用后清零
     * @param code         行展示编号（日志前缀）
     * @param snapshotAddr 导入时快照地址；为空则不校验，非空且与解密地址不符即判失败
     * @param onFail       失败计数回调（可为 null）
     * @param log          日志转发（可为 null）
     */
    static Account resolve(Map<Long, KeyStoreManager.KeyEntry> keyMap, KeyStoreManager mgr,
                           long keyId, char[] keyPwd, String code, String snapshotAddr,
                           Runnable onFail, Logger log) {
        // 私钥引用必须还能解出来：私钥被删时只记这一条的失败，不影响其它账号
        KeyStoreManager.KeyEntry entry = keyMap.get(keyId);
        if (entry == null || entry.cipherText == null || entry.cipherText.isEmpty()) {
            if (onFail != null) onFail.run();
            if (log != null) log.log("❌ " + code + " 失败：私钥缺失（可能已在私钥管理删除）");
            return null;
        }
        ECKeyPair keyPair;
        String fromAddr;
        try {
            String pk = mgr.decryptCipherText(entry.cipherText, keyPwd);
            try {
                keyPair = Web3AndroidUtil.pkToKeyPair(pk);
                fromAddr = Web3AndroidUtil.getAddress(keyPair);
            } finally {
                pk = null;
            }
        } catch (Exception e) {
            if (onFail != null) onFail.run();
            if (log != null) log.log("❌ " + code + " 失败：解密出错 " + Web3AndroidUtil.safeMessage(e));
            return null;
        }
        // 引用行里存的是导入时的快照地址：与实际解密出的地址对不上就不发，防止串号转错人
        if (snapshotAddr != null && !snapshotAddr.isEmpty()
                && !snapshotAddr.equalsIgnoreCase(fromAddr)) {
            if (onFail != null) onFail.run();
            if (log != null) log.log("❌ " + code + " 失败：私钥地址与导入时不一致，已跳过");
            return null;
        }
        return new Account(keyPair, fromAddr);
    }
}
