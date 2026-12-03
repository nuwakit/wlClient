package com.lgns.batch;

import com.lgns.contract.ArenaContractApi;
import com.lgns.manager.AppGlobal;
import com.lgns.manager.KeyStoreManager;
import com.lgns.model.ArenaConfig;
import com.lgns.util.Web3AndroidUtil;

import org.web3j.crypto.ECKeyPair;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterName;
import org.web3j.protocol.core.methods.response.TransactionReceipt;

import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 批量盟主令任务：把「盟主令支付方」里启用账号持有的 ChampionMandate NFT，逐枚转给唯一的主接收方。
 *
 * <p>与批量归集同构（多对一），差异在于转出的是 NFT 而非 ERC20 余额：一个账号可能持有多枚，
 * 每枚一笔 {@code transferFrom(from,to,tokenId)}。执行前用 {@link ArenaContractApi#callMandateTokenIds}
 * 重新取该账号当前持有清单（页面展示只是参考），逐枚串行发送。</p>
 *
 * <p>私钥来源：盟主令支付方只存 key_id 引用，执行时按引用从私钥管理取密文，用私钥密码解密
 * （{@code keyPwd}）——全程不落明文、不复制密文，与归集同口径。</p>
 *
 * <p>资金安全口径（遵循「转一半留半成品」拦截原则）：某账号 DAI 不足以付<b>全部</b>应转笔数的网络费
 * 时，整号跳过、不转一半，避免 NFT 被留在中途；revert / 网络异常时本号剩余枚数不再提交，
 * 重跑会自动取最新清单续转（transferFrom 幂等由「已转出的 token 不再出现在 ownedPage」天然保证）。</p>
 */
public final class BatchMandateTask {

    /** 一行盟主令支付方：私钥引用 + 展示信息 + 页面查询回来的枚数快照 */
    public static class Row {
        /** 展示编号（优先自定义编号） */
        public String code = "";
        /** 引用的私钥 id（key_entry._id） */
        public long keyId;
        /** 持有人地址（导入时快照） */
        public String address = "";
        /** 页面阶段查到的持有枚数，仅作展示与预估；执行时以链上最新清单为准 */
        public int held;
    }

    /** 转出日志回调：文案已拼好，调用方只需追加到界面 */
    public interface LogCallback {
        /** @param message 单行日志，可能来自任意工作线程 */
        void onLog(String message);
    }

    /** 一次批量转出的结果快照 */
    public static class Result {
        /** 成功转出的枚数（= 成功的 transferFrom 笔数） */
        public int successTokens;
        /** 全部转出成功的账号数 */
        public int successAccounts;
        /** 失败/未竟的账号数（私钥缺失、DAI 不足、上链失败；单号失败不影响其它账号） */
        public int failedAccounts;
    }

    private BatchMandateTask() { }

    /**
     * 执行批量盟主令转出：逐账号「解密 → 取最新持有清单 → 逐枚 transferFrom」串行推进。
     *
     * <p>整个流程共用一条 Web3j 连接；每个支付方都是独立账户，nonce 各自现取、逐笔本地递增。
     * 取消请求（{@code Web3AndroidUtil.isCancelRequested}）在每笔与每个账号前检查。</p>
     *
     * @param toAddr 主接收方地址（唯一收款方）
     * @param rows   盟主令支付方行（只处理 held &gt; 0 或链上实际有持有的行）
     * @param keyPwd 私钥管理密码，用于解密引用到的私钥密文；调用方负责用后清零
     */
    public static Result execute(String toAddr, List<Row> rows, char[] keyPwd,
                                 LogCallback cb) throws Exception {
        if (toAddr == null || toAddr.isEmpty()) throw new Exception("未设置主接收方");
        Result result = new Result();
        if (rows == null || rows.isEmpty()) return result;

        // 一次性加载私钥表建索引：逐条查库会让 N 个账号多 N 次 IO
        KeyStoreManager mgr = AppGlobal.getKeyStoreManager();
        Map<Long, KeyStoreManager.KeyEntry> keyMap = new HashMap<>();
        for (KeyStoreManager.KeyEntry k : mgr.loadKeyEntryList()) {
            keyMap.put(k.id, k);
        }

        Web3j web3j = Web3AndroidUtil.dialAny();
        try {
            BigInteger gasPrice = web3j.ethGasPrice().send().getGasPrice();
            BigInteger oneGas = ArenaConfig.GAS_LIMIT_MANDATE_TRANSFER.multiply(gasPrice);

            for (Row r : rows) {
                if (Web3AndroidUtil.isCancelRequested()) {
                    if (cb != null) cb.onLog("⚠ 已取消，剩余账号未转出");
                    break;
                }

                // 私钥引用必须还能解出来：私钥被删时只记这一条失败，不影响其它账号
                KeyStoreManager.KeyEntry entry = keyMap.get(r.keyId);
                if (entry == null || entry.cipherText == null || entry.cipherText.isEmpty()) {
                    result.failedAccounts++;
                    if (cb != null) cb.onLog("❌ " + r.code + " 失败：私钥缺失（可能已在私钥管理删除）");
                    continue;
                }
                String pk;
                ECKeyPair keyPair;
                String fromAddr;
                try {
                    pk = mgr.decryptCipherText(entry.cipherText, keyPwd);
                    keyPair = Web3AndroidUtil.pkToKeyPair(pk);
                    fromAddr = Web3AndroidUtil.getAddress(keyPair);
                    pk = null;
                } catch (Exception e) {
                    result.failedAccounts++;
                    if (cb != null) cb.onLog("❌ " + r.code + " 失败：解密出错 " + Web3AndroidUtil.safeMessage(e));
                    continue;
                }
                // 引用行存的是导入时快照地址：与解密出的地址对不上就不发，防止串号转错人
                if (r.address != null && !r.address.isEmpty()
                        && !r.address.equalsIgnoreCase(fromAddr)) {
                    result.failedAccounts++;
                    if (cb != null) cb.onLog("❌ " + r.code + " 失败：私钥地址与导入时不一致，已跳过");
                    continue;
                }

                try {
                    // ① 取该账号当前持有的全部 tokenId（执行时的最新清单）
                    List<BigInteger> ids = ArenaContractApi.callMandateTokenIds(web3j, fromAddr);
                    if (ids == null) {
                        result.failedAccounts++;
                        if (cb != null) cb.onLog("❌ " + r.code + " 失败：持有清单查询出错，未发交易");
                        continue;
                    }
                    if (ids.isEmpty()) {
                        if (cb != null) cb.onLog("⏭ " + r.code + " 当前无持有盟主令，跳过");
                        continue;
                    }

                    // ② DAI 需够付本号全部笔数的网络费，否则整号跳过（不转一半留半成品）
                    BigInteger needGas = oneGas.multiply(BigInteger.valueOf(ids.size()));
                    BigInteger dai = ArenaContractApi.callGasTokenBalance(web3j, fromAddr);
                    if (dai.compareTo(needGas) < 0) {
                        result.failedAccounts++;
                        if (cb != null) cb.onLog("❌ " + r.code + " 失败：DAI 不足以付 " + ids.size()
                                + " 笔转出网络费（需 " + BatchTransferTask.formatGas(needGas, 6)
                                + " DAI，现有 " + BatchTransferTask.formatGas(dai, 6) + " DAI），整号跳过");
                        continue;
                    }

                    // ③ 逐枚 transferFrom：nonce 本地递增；revert/网络异常时本号剩余枚数不再提交
                    BigInteger nonce = web3j.ethGetTransactionCount(fromAddr,
                            DefaultBlockParameterName.PENDING).send().getTransactionCount();
                    int transferred = 0;
                    boolean aborted = false;
                    for (BigInteger tokenId : ids) {
                        if (Web3AndroidUtil.isCancelRequested()) {
                            if (cb != null) cb.onLog("🛑 " + r.code + " 已停在中途：剩余枚数未转出");
                            aborted = true;
                            break;
                        }
                        try {
                            TransactionReceipt rcpt = ArenaContractApi.doMandateTransferFrom(
                                    web3j, keyPair, fromAddr, toAddr, tokenId, nonce, gasPrice, null);
                            transferred++;
                            nonce = nonce.add(BigInteger.ONE);
                            if (rcpt == null) { /* 保留引用，回执仅用于确认已上链 */ }
                        } catch (ArenaContractApi.RevertedTxException rv) {
                            if (cb != null) cb.onLog("✖ " + r.code + " 第 " + (transferred + 1)
                                    + " 枚转出回滚(revert)，本号剩余枚数不再提交：" + Web3AndroidUtil.safeMessage(rv));
                            aborted = true;
                            break;
                        } catch (java.io.IOException io) {
                            if (cb != null) cb.onLog("⚠ " + r.code + " 广播网络异常："
                                    + Web3AndroidUtil.safeMessage(io) + "，本号剩余枚数不再提交，重跑将自动续转");
                            aborted = true;
                            break;
                        }
                    }
                    result.successTokens += transferred;
                    if (transferred > 0 && !aborted) result.successAccounts++;
                    if (aborted || transferred == 0) result.failedAccounts++;
                    if (cb != null) {
                        cb.onLog("✅ " + r.code + " 转出 " + transferred + "/" + ids.size() + " 枚 → 主接收方"
                                + (aborted ? "（剩余未转，可重跑续转）" : ""));
                    }
                } catch (Exception e) {
                    result.failedAccounts++;
                    if (cb != null) cb.onLog("❌ " + r.code + " 失败：" + Web3AndroidUtil.safeMessage(e));
                }
            }
        } finally {
            try { web3j.shutdown(); } catch (Exception ignored) { }
        }
        return result;
    }
}
