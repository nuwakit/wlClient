package com.lgns.ui.activity;

import android.os.Bundle;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.lgns.R;
import com.lgns.batch.BatchGasFundTask;
import com.lgns.contract.ArenaContractApi;
import com.lgns.manager.ApprenticeBookManager;
import com.lgns.model.ApprenticeItem;
import com.lgns.util.Web3AndroidUtil;

import org.web3j.protocol.Web3j;

import java.math.BigInteger;
import java.util.List;
import java.util.Locale;

/**
 * 师傅「查看」→ 徒弟汇总统计页。
 *
 * <p>需求：师傅管理的「查看」不再展示转账记录，而是该师傅的徒弟统计。链上只有
 * {@code masterOf(门徒)→师傅}、没有反查「某师傅的全部徒弟」的函数，故只能遍历本 App
 * 门徒名单逐个 {@code masterOf} 比对命中者计数；师徒分成合计直接取师傅地址自身的
 * {@code lineagePending}（合约口径即该师傅当前可领的全部门徒分成，比按门徒累加更准）。</p>
 *
 * <p>查询失败与「0 个徒弟」严格区分，不伪造：节点连不上、或全部门徒都查不到拜师状态时，
 * 走失败态提示，绝不显示成「0 人」误导。全程只读、后台线程执行，离开页面结果作废。</p>
 */
public class MasterDiscipleStatsActivity extends BaseActivity {

    public static final String EXTRA_ADDRESS = "extra_master_address";
    public static final String EXTRA_LABEL = "extra_master_label";

    private String address;
    private String label;

    private ProgressBar pbLoading;
    private View svResult, layoutEmpty;
    private TextView tvSubtitle, tvDiscipleCount, tvLineageValue, tvScopeNote, tvEmptyMsg;

    /** 在途去抖：连点返回/重进只认最后一次，旧线程结果作废 */
    private volatile boolean destroyed = false;
    private final java.util.concurrent.atomic.AtomicInteger loadSeq =
            new java.util.concurrent.atomic.AtomicInteger();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_master_disciple_stats);

        address = getIntent().getStringExtra(EXTRA_ADDRESS);
        label = getIntent().getStringExtra(EXTRA_LABEL);

        pbLoading = findViewById(R.id.pb_loading);
        svResult = findViewById(R.id.sv_result);
        layoutEmpty = findViewById(R.id.layout_empty);
        tvSubtitle = findViewById(R.id.tv_subtitle);
        tvDiscipleCount = findViewById(R.id.tv_disciple_count);
        tvLineageValue = findViewById(R.id.tv_lineage_value);
        tvScopeNote = findViewById(R.id.tv_scope_note);
        tvEmptyMsg = findViewById(R.id.tv_empty_msg);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        tvSubtitle.setText(label == null || label.isEmpty() ? shortAddr(address) : label);

        loadData();
    }

    private void loadData() {
        final int seq = loadSeq.incrementAndGet();
        pbLoading.setVisibility(View.VISIBLE);
        svResult.setVisibility(View.GONE);
        layoutEmpty.setVisibility(View.GONE);
        com.lgns.util.AppExecutors.get().networkIO().execute(() -> {
            // 先在本地读门徒名单（SQLite），再上链逐个比对
            final List<ApprenticeItem> disciples = new ApprenticeBookManager(this).loadApprenticeList();
            int count = 0;
            int candidates = 0;
            int queryFail = 0;
            String firstErr = null;
            BigInteger lineage = null;
            boolean dialFail = false;
            Web3j web3j = null;
            try {
                web3j = Web3AndroidUtil.dialAny();
                final String master = address == null ? "" : address.toLowerCase(Locale.US);
                for (ApprenticeItem d : disciples) {
                    if (d.address == null || d.address.isEmpty()) continue;
                    candidates++;
                    try {
                        String m = ArenaContractApi.callMasterOf(web3j, d.address);
                        if (m != null && !m.isEmpty() && m.toLowerCase(Locale.US).equals(master)) {
                            count++;
                        }
                    } catch (Exception e) {
                        queryFail++;
                        if (firstErr == null) firstErr = Web3AndroidUtil.safeMessage(e);
                    }
                }
                // 师徒分成合计：取师傅自身可领额度（口径见类注释）
                try {
                    lineage = ArenaContractApi.callLineagePending(web3j, address);
                } catch (Exception e) {
                    lineage = null;
                }
            } catch (Exception e) {
                dialFail = true;
                firstErr = Web3AndroidUtil.safeMessage(e);
            } finally {
                if (web3j != null) {
                    try { web3j.shutdown(); } catch (Exception ignored) { }
                }
            }

            final int fCount = count;
            final int fCandidates = candidates;
            final int fQueryFail = queryFail;
            final BigInteger fLineage = lineage;
            final boolean fDialFail = dialFail;
            final String fErr = firstErr;
            runOnUiThread(() -> {
                if (destroyed || seq != loadSeq.get()) return;
                pbLoading.setVisibility(View.GONE);
                // 节点连不上，或所有门徒都查不到拜师状态：按失败处理，不谎报「0 个徒弟」
                if (fDialFail) {
                    showEmpty(getString(R.string.master_stats_dial_fail));
                    return;
                }
                if (fCandidates > 0 && fQueryFail == fCandidates) {
                    showEmpty(getString(R.string.master_stats_query_fail_fmt,
                            fErr == null ? getString(R.string.common_error) : fErr));
                    return;
                }
                if (fCandidates == 0) {
                    showEmpty(getString(R.string.master_stats_no_apprentice));
                    return;
                }
                // 出结果
                tvDiscipleCount.setText(getString(R.string.master_stats_disciple_count_fmt, fCount));
                if (fLineage == null) {
                    tvLineageValue.setText(R.string.master_stats_lineage_unavailable);
                } else {
                    tvLineageValue.setText(getString(R.string.master_stats_lineage_value_fmt,
                            BatchGasFundTask.formatWei(fLineage, 4)));
                }
                // 部分门徒查询失败：统计口径下方补一句，提示数字可能偏少，不静默
                if (fQueryFail > 0) {
                    tvScopeNote.setText(getString(R.string.master_stats_scope_note) + "\n"
                            + getString(R.string.master_stats_query_fail_fmt,
                            fErr == null ? getString(R.string.common_error) : fErr));
                } else {
                    tvScopeNote.setText(R.string.master_stats_scope_note);
                }
                svResult.setVisibility(View.VISIBLE);
            });
        });
    }

    private void showEmpty(String msg) {
        svResult.setVisibility(View.GONE);
        layoutEmpty.setVisibility(View.VISIBLE);
        tvEmptyMsg.setText(msg);
    }

    private String shortAddr(String addr) {
        if (addr == null || addr.isEmpty()) return "--";
        if (addr.length() <= 12) return addr;
        return addr.substring(0, 6) + "…" + addr.substring(addr.length() - 4);
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        loadSeq.incrementAndGet();
        super.onDestroy();
    }
}
