package com.lgns.ui.activity;

import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.lgns.R;
import com.lgns.batch.BatchMandateTask;
import com.lgns.contract.ArenaContractApi;
import com.lgns.helper.CryptoKeyPrompt;
import com.lgns.helper.StatusTipDialog;
import com.lgns.manager.AppLogDbHelper;
import com.lgns.manager.MandateBookManager;
import com.lgns.model.CollectPayerItem;
import com.lgns.model.PayerItem;
import com.lgns.util.Web3AndroidUtil;

import org.web3j.protocol.Web3j;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 批量盟主令页：把各「盟主令支付方」启用账号持有的 ChampionMandate NFT，整批转给唯一的主接收方。
 *
 * <p>与批量归集同构（多对一），差异是转出的是按枚的 NFT 而非 ERC20 余额，且<b>没有阈值概念</b>：
 * 上半部分卡是主接收方与「预计转出合计（枚）」，下半部分明细是各支付方及其当前持有的枚数。</p>
 *
 * <p>数据流：先读库铺出启用名单，再单连接逐行查 {@code balanceOf} 得枚数；展示值只是参考，
 * 执行时 {@link BatchMandateTask} 会再按最新 {@code ownedPage} 清单复核并逐枚 transferFrom。</p>
 *
 * <p>私钥密码走私钥管理体系（{@link CryptoKeyPrompt#show}）：盟主令支付方只存引用，
 * 解密用的始终是私钥管理那份密码。</p>
 */
public class BatchMandateActivity extends BaseActivity {

    /** 头部卡（主接收方 + 合计）与明细行共用，position 0 固定为头部 */
    private static final int TYPE_HEADER = 0;
    private static final int TYPE_ITEM = 1;

    private final List<BatchMandateTask.Row> rows = new ArrayList<>();
    private MandateAdapter adapter;

    private RecyclerView rvMandate;
    private View layoutState, pbState, btnConfirm;
    private TextView tvStateTitle, tvStateMsg, btnStateAction;

    private PayerItem receiver;
    /** 本次预计转出的合计枚数（所有支付方当前持有枚数相加，仅作预估） */
    private int totalTokens;
    /** 有盟主令可转的支付方数量（= 实际会发起 transferFrom 的账号数） */
    private int nonzeroRows;
    private boolean countQuerying;
    private boolean countFailed;
    /** 本轮枚数查询的失败原因：点「开始转出」时再弹一次，不让它悄悄溜过去 */
    private String lastQueryError;
    private boolean running;
    /** 每次 reload 自增，丢弃过期的异步回调 */
    private int loadSeq;

    // region 生命周期

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_batch_mandate);

        rvMandate = findViewById(R.id.rv_mandate);
        layoutState = findViewById(R.id.layout_state);
        pbState = findViewById(R.id.pb_state);
        tvStateTitle = findViewById(R.id.tv_state_title);
        tvStateMsg = findViewById(R.id.tv_state_msg);
        btnStateAction = findViewById(R.id.btn_state_action);
        btnConfirm = findViewById(R.id.btn_confirm);

        adapter = new MandateAdapter();
        rvMandate.setLayoutManager(new LinearLayoutManager(this));
        rvMandate.setAdapter(adapter);

        findViewById(R.id.btn_back).setOnClickListener(v -> onBackPressed());
        findViewById(R.id.btn_cancel).setOnClickListener(v -> onBackPressed());
        // 盟主令支付方在盟主令支付方管理里维护，这里留一个直达入口
        findViewById(R.id.btn_manage_mandate_payer).setOnClickListener(v ->
                startActivity(new Intent(this, MandatePayerManageActivity.class)));
        btnConfirm.setOnClickListener(v -> startTransfer());
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 名单与主接收方都可能刚被改过，每次回来都重读
        reload();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        running = false;
    }

    // endregion

    // region 数据装载

    /**
     * 两阶段重载：先读库把主接收方与支付方名单铺出来，再逐行查链上持有枚数。
     *
     * <p>每次重载自增 {@code loadSeq}，旧回调回来时序号对不上就直接丢弃，
     * 避免用户在几个页面之间来回切换导致前一次的结果覆盖后一次。</p>
     */
    private void reload() {
        final int seq = ++loadSeq;
        countQuerying = true;
        countFailed = false;
        lastQueryError = null;
        if (rows.isEmpty()) {
            showLoadingState();
        } else {
            adapter.notifyDataSetChanged();
        }

        // 阶段一：只读库（主接收方 / 启用的盟主令支付方），马上就能渲染出来
        com.lgns.util.AppExecutors.get().networkIO().execute(() -> {
            MandateBookManager book = new MandateBookManager(this);
            PayerItem master = book.getReceiverMaster();
            final List<BatchMandateTask.Row> built = new ArrayList<>();
            for (CollectPayerItem it : book.loadPayerList()) {
                if (!it.enabled) continue;
                BatchMandateTask.Row r = new BatchMandateTask.Row();
                r.code = it.label();
                r.keyId = it.keyId;
                r.address = it.address;
                built.add(r);
            }
            final PayerItem fMaster = master;

            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || seq != loadSeq) return;
                applyLocal(built, fMaster);
                queryChain(seq);
            });
        });
    }

    private void applyLocal(List<BatchMandateTask.Row> data, PayerItem master) {
        receiver = master;
        totalTokens = 0;
        nonzeroRows = 0;

        rows.clear();
        rows.addAll(data);
        for (BatchMandateTask.Row r : rows) {
            r.held = 0;
        }

        if (rows.isEmpty()) {
            showEmptyState();
        } else {
            showContentState();
            adapter.notifyDataSetChanged();
        }
        refreshActions();
    }

    /** 阶段二：单连接逐行查支付方盟主令持有枚数（balanceOf） */
    private void queryChain(int seq) {
        if (rows.isEmpty()) {
            countQuerying = false;
            refreshActions();
            return;
        }
        final List<BatchMandateTask.Row> targets = new ArrayList<>(rows);
        com.lgns.util.AppExecutors.get().networkIO().execute(() -> {
            String error = null;
            Web3j w3 = null;
            try {
                w3 = Web3AndroidUtil.dialAny();
                for (BatchMandateTask.Row r : targets) {
                    r.held = ArenaContractApi.callMandateBalanceOf(w3, r.address);
                }
            } catch (Exception e) {
                error = Web3AndroidUtil.safeMessage(e);
            } finally {
                if (w3 != null) {
                    try { w3.shutdown(); } catch (Exception ignored) { }
                }
            }
            final String fErr = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || seq != loadSeq) return;
                applyChain(fErr);
            });
        });
    }

    private void applyChain(String error) {
        countQuerying = false;
        countFailed = error != null;
        lastQueryError = error;

        totalTokens = 0;
        nonzeroRows = 0;
        for (BatchMandateTask.Row r : rows) {
            if (r.held > 0) {
                totalTokens += r.held;
                nonzeroRows++;
            }
        }

        adapter.notifyDataSetChanged();
        refreshActions();

        if (countFailed && !rows.isEmpty()) {
            StatusTipDialog.show(this, StatusTipDialog.TONE_ERROR, R.drawable.ic_warning_svg,
                    getString(R.string.fund_query_fail_title),
                    getString(R.string.fund_query_fail_msg_fmt, error),
                    getString(R.string.btn_retry), this::reload,
                    getString(R.string.btn_cancel), null);
        }
    }

    // endregion

    // region 按钮状态

    private void refreshActions() {
        // 与批量归集一致：只在「正在查询枚数 / 转出中 / 没有支付方」时置灰。
        // 没设主接收方、枚数都是 0 都不置灰——点下去再告诉用户原因
        boolean ok = !running && !countQuerying && !rows.isEmpty();
        btnConfirm.setAlpha(ok ? 1f : 0.5f);
        btnConfirm.setClickable(ok);
    }

    // endregion

    // region 状态视图

    private void showLoadingState() {
        layoutState.setVisibility(View.VISIBLE);
        rvMandate.setVisibility(View.INVISIBLE);
        pbState.setVisibility(View.VISIBLE);
        tvStateTitle.setText(R.string.batch_mandate_state_loading_title);
        tvStateMsg.setText(R.string.batch_mandate_state_loading_msg);
        tvStateMsg.setVisibility(View.VISIBLE);
        setStateAction(getString(R.string.btn_cancel), this::finish);
    }

    private void showEmptyState() {
        layoutState.setVisibility(View.VISIBLE);
        rvMandate.setVisibility(View.INVISIBLE);
        pbState.setVisibility(View.GONE);
        tvStateTitle.setText(R.string.batch_mandate_state_empty_title);
        tvStateMsg.setText(R.string.batch_mandate_state_empty_msg);
        tvStateMsg.setVisibility(View.VISIBLE);
        setStateAction(getString(R.string.batch_mandate_go_payer),
                () -> startActivity(new Intent(this, MandatePayerManageActivity.class)));
    }

    private void showContentState() {
        layoutState.setVisibility(View.GONE);
        rvMandate.setVisibility(View.VISIBLE);
    }

    private void setStateAction(CharSequence text, Runnable action) {
        if (text == null || text.length() == 0) {
            btnStateAction.setVisibility(View.GONE);
            return;
        }
        btnStateAction.setVisibility(View.VISIBLE);
        btnStateAction.setText(text);
        btnStateAction.setOnClickListener(v -> {
            if (action != null) action.run();
        });
    }

    // endregion

    // region 执行转出

    private void startTransfer() {
        if (running) return;
        if (receiver == null || receiver.address == null || receiver.address.isEmpty()) {
            StatusTipDialog.show(this, StatusTipDialog.TONE_WARN, R.drawable.ic_warning_svg,
                    getString(R.string.batch_mandate_no_receiver), null,
                    getString(R.string.batch_mandate_go_receiver), () ->
                            startActivity(new Intent(this, MandateReceiverManageActivity.class)),
                    getString(R.string.btn_cancel), null);
            return;
        }
        if (rows.isEmpty()) {
            Toast.makeText(this, R.string.batch_mandate_state_empty_title, Toast.LENGTH_LONG).show();
            return;
        }
        if (countFailed) {
            StatusTipDialog.show(this, StatusTipDialog.TONE_ERROR, R.drawable.ic_warning_svg,
                    getString(R.string.fund_query_fail_title),
                    getString(R.string.fund_query_fail_msg_fmt, lastQueryError),
                    getString(R.string.btn_retry), this::reload,
                    getString(R.string.btn_cancel), null);
            return;
        }
        // 查询还在跑：按钮此时是置灰的，这只是一道兜底
        if (countQuerying) {
            Toast.makeText(this, R.string.batch_mandate_querying, Toast.LENGTH_SHORT).show();
            return;
        }
        if (nonzeroRows <= 0) {
            Toast.makeText(this, R.string.batch_mandate_nothing, Toast.LENGTH_LONG).show();
            return;
        }

        final int fAccounts = nonzeroRows;
        final int fTokens = totalTokens;
        // 二次确认：NFT 整批转出不可逆，先讲清笔数与枚数
        StatusTipDialog.show(this, StatusTipDialog.TONE_WARN, R.drawable.ic_warning_svg,
                getString(R.string.batch_mandate_confirm_title),
                getString(R.string.batch_mandate_confirm_msg, fAccounts, fTokens),
                getString(R.string.btn_ok), this::doTransfer,
                getString(R.string.btn_cancel), null);
    }

    /** 真正发起批量转出：私钥密码走私钥体系，确认后进入执行态 */
    private void doTransfer() {
        if (running) return;
        // 盟主令支付方引用的是私钥管理，密码校验走私钥体系那套
        CryptoKeyPrompt.show(this, key -> {
            running = true;
            btnConfirm.setAlpha(0.5f);
            btnConfirm.setClickable(false);
            // 头部计数位置改显示「转出中…」
            adapter.notifyDataSetChanged();

            final String toAddr = receiver.address;
            com.lgns.util.AppExecutors.get().networkIO().execute(() -> {
                BatchMandateTask.Result result = null;
                String error = null;
                try {
                    result = BatchMandateTask.execute(toAddr, rows, key, msg ->
                            AppLogDbHelper.getInstance(this).insertLog("", "MANDATE", msg, System.currentTimeMillis()));
                } catch (Exception e) {
                    error = Web3AndroidUtil.safeMessage(e);
                } finally {
                    Arrays.fill(key, (char) 0);
                }
                final BatchMandateTask.Result fRes = result;
                final String fErr = error;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    running = false;
                    adapter.notifyDataSetChanged();
                    refreshActions();
                    if (fErr != null) {
                        StatusTipDialog.show(this, StatusTipDialog.TONE_ERROR, R.drawable.ic_warning_svg,
                                getString(R.string.transfer_fail_title), fErr);
                        return;
                    }
                    String msg = getString(R.string.batch_mandate_done_fmt, fRes.successTokens, fRes.failedAccounts);
                    AppLogDbHelper.getInstance(this).insertLog("", "MANDATE", msg, System.currentTimeMillis());
                    StatusTipDialog.show(this,
                            fRes.failedAccounts > 0 ? StatusTipDialog.TONE_WARN : StatusTipDialog.TONE_SUCCESS,
                            R.drawable.ic_menu_check_svg,
                            getString(R.string.batch_mandate_result_title), msg,
                            getString(R.string.btn_ok), this::reload, null, null);
                });
            });
        });
    }

    // endregion

    // region 列表适配器

    private class MandateAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        @Override
        public int getItemViewType(int position) {
            return position == 0 ? TYPE_HEADER : TYPE_ITEM;
        }

        @Override
        public int getItemCount() {
            return rows.size() + 1;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            if (viewType == TYPE_HEADER) {
                return new HeaderVH(inflater.inflate(R.layout.item_mandate_header, parent, false));
            }
            return new RowVH(inflater.inflate(R.layout.item_transfer_row, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            if (holder instanceof HeaderVH) {
                bindHeader((HeaderVH) holder);
            } else {
                bindRow((RowVH) holder, position - 1);
            }
        }

        private void bindHeader(HeaderVH h) {
            // 明细计数兼作执行进度位：转出中优先显示状态
            h.tvDetailCount.setText(running ? getString(R.string.batch_mandate_running)
                    : getString(R.string.batch_mandate_detail_count_fmt, rows.size(), totalTokens));

            if (receiver == null) {
                h.tvReceiverNo.setText(R.string.batch_mandate_receiver_unset);
                h.tvReceiverAddr.setText("");
            } else {
                h.tvReceiverNo.setText(receiver.label());
                h.tvReceiverAddr.setText(shortAddr(receiver.address));
            }

            if (countQuerying) {
                h.tvTotalMandate.setText(R.string.batch_mandate_querying);
            } else {
                h.tvTotalMandate.setText(getString(R.string.batch_mandate_total_fmt, totalTokens));
            }

            // 提示优先级：未设置主接收方 > 查询失败 > 全部无盟主令
            String tip = null;
            if (receiver == null) {
                tip = getString(R.string.batch_mandate_no_receiver);
            } else if (countQuerying || countFailed) {
                tip = countFailed ? getString(R.string.fund_query_fail_title) : null;
            } else if (nonzeroRows <= 0) {
                tip = getString(R.string.batch_mandate_nothing);
            }
            h.layoutReceiverTip.setVisibility(tip == null ? View.GONE : View.VISIBLE);
            if (tip != null) h.tvReceiverTip.setText(tip);
        }

        private void bindRow(RowVH h, int index) {
            BatchMandateTask.Row r = rows.get(index);
            h.tvSeq.setText(String.valueOf(index + 1));
            h.tvCode.setText(r.code);
            h.tvAddr.setText(shortAddr(r.address));
            if (countQuerying) {
                h.tvRatio.setText(R.string.transfer_amount_querying);
                h.tvAmount.setText(R.string.transfer_amount_querying);
                return;
            }
            if (r.held > 0) {
                h.tvRatio.setText(getString(R.string.batch_mandate_row_count_fmt, r.held));
                h.tvAmount.setText(getString(R.string.batch_mandate_row_transfer_fmt, r.held));
            } else {
                h.tvRatio.setText("");
                h.tvAmount.setText(R.string.batch_mandate_row_none);
            }
        }

        private String shortAddr(String addr) {
            if (addr == null || addr.isEmpty()) return "";
            return addr.length() > 10
                    ? addr.substring(0, 6) + "..." + addr.substring(addr.length() - 4) : addr;
        }
    }

    /** 头部 ViewHolder：主接收方编号/地址、预计转出合计、提示条与明细计数 */
    static class HeaderVH extends RecyclerView.ViewHolder {
        final TextView tvReceiverNo, tvReceiverAddr, tvTotalMandate, tvReceiverTip, tvDetailCount;
        final View layoutReceiverTip;

        HeaderVH(View v) {
            super(v);
            tvReceiverNo = v.findViewById(R.id.tv_receiver_no);
            tvReceiverAddr = v.findViewById(R.id.tv_receiver_addr);
            tvTotalMandate = v.findViewById(R.id.tv_total_mandate);
            tvReceiverTip = v.findViewById(R.id.tv_receiver_tip);
            tvDetailCount = v.findViewById(R.id.tv_detail_count);
            layoutReceiverTip = v.findViewById(R.id.layout_receiver_tip);
        }
    }

    /** 明细行 ViewHolder：序号/编号/地址/持有枚数/转出枚数（复用转账行布局） */
    static class RowVH extends RecyclerView.ViewHolder {
        final TextView tvSeq, tvCode, tvRatio, tvAddr, tvAmount;

        RowVH(View v) {
            super(v);
            tvSeq = v.findViewById(R.id.tv_seq);
            tvCode = v.findViewById(R.id.tv_code);
            tvRatio = v.findViewById(R.id.tv_ratio);
            tvAddr = v.findViewById(R.id.tv_addr);
            tvAmount = v.findViewById(R.id.tv_amount);
        }
    }
    // endregion

}
