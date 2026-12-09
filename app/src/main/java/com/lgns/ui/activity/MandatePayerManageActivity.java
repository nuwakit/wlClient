package com.lgns.ui.activity;

import android.content.Intent;

import com.lgns.R;
import com.lgns.contract.ArenaContractApi;
import com.lgns.manager.KeyPayerBook;
import com.lgns.manager.MandateBookManager;
import com.lgns.model.PayerItem;
import com.lgns.util.AppExecutors;
import com.lgns.util.Web3AndroidUtil;

import org.web3j.protocol.Web3j;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 盟主令支付方管理页：维护批量盟主令的出资名单——每个账号把自己持有的 ChampionMandate NFT 转给主接收方。
 *
 * <p>与归集支付方页同构（都从私钥管理「导入引用」，表里只存 key_id + 展示快照，密文与密码始终只留在
 * 私钥管理那一份），公共骨架见 {@link BaseKeyPayerListActivity}。差异：每行下方回填该账号当前持有的
 * <b>盟主令枚数</b>（{@code balanceOf}），未查回前显示「查询中…」，查失败显示「--」，绝不伪造 0。</p>
 *
 * <p>枚数是纯 NFT 计数（单位：枚），不涉及金额，故概览卡仍是总条数/已启用/分组数三列。
 * 行尾「查看」跳 {@link MandateStatsActivity}（只读，无转账含义）。</p>
 */
public class MandatePayerManageActivity extends BaseKeyPayerListActivity {

    /** 枚数回填去抖：重进/刷新只认最后一次，旧线程结果作废；离开页面停止回填 */
    private final AtomicInteger countSeq = new AtomicInteger();
    private volatile boolean destroyed = false;

    @Override
    protected int getContentLayout() {
        return R.layout.activity_mandate_payer_manage;
    }

    @Override
    protected KeyPayerBook createBook() {
        return new MandateBookManager(this);
    }

    @Override
    protected boolean keyAlreadyImported(long keyId) {
        return ((MandateBookManager) book).mandatePayerKeyExists(keyId);
    }

    @Override
    protected int strImportSubtitle() { return R.string.mandate_import_subtitle; }

    @Override
    protected void onRowQuery(PayerItem item) {
        Intent intent = new Intent(this, MandateStatsActivity.class);
        intent.putExtra(MandateStatsActivity.EXTRA_ADDRESS, item.address);
        intent.putExtra(MandateStatsActivity.EXTRA_LABEL, item.label());
        startActivity(intent);
    }

    /** 列表落地前先把副值置为「查询中…」（无地址则留空） */
    @Override
    protected void decorateItem(PayerItem it) {
        String loading = getString(R.string.mandate_payer_count_loading);
        it.subNote = it.address == null || it.address.isEmpty() ? null : loading;
    }

    /** 列表绑定完成后启动第二波链上枚数回填 */
    @Override
    protected void afterListBound(List<PayerItem> data) {
        startCountQuery(new ArrayList<>(data));
    }

    @Override
    protected void onSelfDestroy() {
        destroyed = true;
        countSeq.incrementAndGet();
    }

    /**
     * 第二波：逐个支付方 {@code balanceOf} 查盟主令枚数回填副值行。
     * 全程只读、后台串行（列表规模有限）；dial 失败则整批回落「--」，不谎报 0。
     */
    private void startCountQuery(final List<PayerItem> targets) {
        List<PayerItem> pending = new ArrayList<>();
        for (PayerItem it : targets) {
            if (it.address != null && !it.address.isEmpty()) pending.add(it);
        }
        if (pending.isEmpty()) return;
        final int seq = countSeq.incrementAndGet();
        AppExecutors.get().networkIO().execute(() -> {
            Web3j web3j = null;
            boolean dialFail = false;
            try {
                web3j = Web3AndroidUtil.dialAny();
            } catch (Exception e) {
                dialFail = true;
            }
            if (dialFail) {
                for (PayerItem it : pending) it.subNote = getString(R.string.mandate_payer_count_failed);
                if (web3j != null) { try { web3j.shutdown(); } catch (Exception ignored) { } }
                runOnUiThread(() -> { if (!destroyed && seq == countSeq.get()) adapter.notifyDataSetChanged(); });
                return;
            }
            for (PayerItem it : pending) {
                if (destroyed || seq != countSeq.get()) {
                    try { web3j.shutdown(); } catch (Exception ignored) { }
                    return;
                }
                try {
                    int n = ArenaContractApi.callMandateBalanceOf(web3j, it.address);
                    it.subNote = getString(R.string.mandate_payer_count_fmt, n);
                } catch (Exception e) {
                    it.subNote = getString(R.string.mandate_payer_count_failed);
                }
                // 每查完一条就回填一次，用户能看到枚数逐条出现，不必等全批
                runOnUiThread(() -> { if (!destroyed && seq == countSeq.get()) adapter.notifyDataSetChanged(); });
            }
            try { web3j.shutdown(); } catch (Exception ignored) { }
        });
    }

    @Override
    protected int strDeleteTitle() { return R.string.mandate_payer_delete_title; }

    @Override
    protected int strDeleteMsg() { return R.string.mandate_payer_delete_msg_fmt; }

    @Override
    protected int strEditTitle() { return R.string.mandate_payer_edit_title; }

    @Override
    protected int strEditSubtitle() { return R.string.mandate_payer_edit_subtitle; }

    @Override
    protected int strImportEmpty() { return R.string.mandate_import_empty; }

    @Override
    protected int strImportNoneSelected() { return R.string.mandate_import_none_selected; }

    @Override
    protected int strImportSavedFmt() { return R.string.mandate_import_saved_fmt; }

    @Override
    protected int strImportAllExists() { return R.string.mandate_import_all_exists; }

    @Override
    protected int strKeyNoAddr() { return R.string.mandate_key_no_addr; }

    @Override
    protected int strImportStateDone() { return R.string.mandate_import_state_done; }
}
