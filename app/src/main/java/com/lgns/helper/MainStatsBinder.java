package com.lgns.helper;

import android.app.Activity;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.List;

import com.lgns.R;
import com.lgns.contract.ArenaContractApi;
import com.lgns.model.ArenaConfig;
import com.lgns.ui.adapter.AccountStatsAdapter;

/**
 * 主界面统计面板绑定器（阶段5 从 {@code MainActivity} 拆出）。
 *
 * <p>只负责「汇总栏这几个 View 的取值与渲染」：同步进度条开关、失败态提示、
 * 本地默认三分支（标签/就绪值/占位）、按行重算汇总，以及两个纯计算函数
 * {@link #calcNetEarnings} / {@link #formatToken}。它不碰 statsSeq/statsPhase、
 * accountStatsAdapter、链上 RPC 编排——那些仍由 MainActivity 持有，本类只做「拿到值之后怎么画」。</p>
 *
 * <p>线程模型沿用调用方约定：所有 View 写入方法都必须在主线程调用（MainActivity 的
 * 网络回调已通过 {@code runOnUiThread} 收敛到主线程）。两个纯函数无状态、可任意线程调用。</p>
 */
public class MainStatsBinder {

    private final Activity activity;
    private final TextView tvSummaryEnterLabel;
    private final TextView tvSummaryEnter;
    private final TextView tvSummaryTodayWin;
    private final TextView tvSummaryTotalWin;
    private final TextView tvSummaryPrize;
    // 汇总行下方的同步细进度条：批量查询期间显示，查完隐藏
    private final ProgressBar pbStatsSync;

    public MainStatsBinder(Activity activity,
                           TextView tvSummaryEnterLabel, TextView tvSummaryEnter,
                           TextView tvSummaryTodayWin, TextView tvSummaryTotalWin,
                           TextView tvSummaryPrize, ProgressBar pbStatsSync) {
        this.activity = activity;
        this.tvSummaryEnterLabel = tvSummaryEnterLabel;
        this.tvSummaryEnter = tvSummaryEnter;
        this.tvSummaryTodayWin = tvSummaryTodayWin;
        this.tvSummaryTotalWin = tvSummaryTotalWin;
        this.tvSummaryPrize = tvSummaryPrize;
        this.pbStatsSync = pbStatsSync;
    }

    /** 汇总栏在失败态下兼作重试入口：把点击监听挂到入场数视图上（其余状态点按无副作用）。 */
    public void setEnterClickListener(View.OnClickListener listener) {
        if (tvSummaryEnter != null) {
            tvSummaryEnter.setOnClickListener(listener);
        }
    }

    // 同步细进度条开关：整列表的同步信号只在这里表达，不在行上重复；
    // 显示时把进度归零，避免上一次刷新的比例残留
    public void showSyncBar(boolean show) {
        if (pbStatsSync != null) {
            if (show) pbStatsSync.setProgress(0);
            pbStatsSync.setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }

    /**
     * 同步进度条按比例推进：进度按「三波查询」计，第一波主体数据、第二波今日冠军、
     * 第三波待领额度，各占一份。用确定进度而不是一直转的不确定条，地址多时用户能看到数字在涨。
     */
    public void updateSyncProgress(int doneUnits, int totalUnits) {
        if (pbStatsSync == null || totalUnits <= 0) return;
        pbStatsSync.setProgress((int) Math.min(100L, doneUnits * 100L / totalUnits));
    }

    // 统计不可用：汇总栏改成提示语兼重试入口，避免用户把占位 0 当真实数据
    public void showStatsUnavailable() {
        showSyncBar(false);
        tvSummaryEnter.setText(R.string.stats_load_failed_retry);
        tvSummaryTodayWin.setText(R.string.common_placeholder);
        tvSummaryTotalWin.setText(R.string.common_placeholder);
        tvSummaryPrize.setText(R.string.common_placeholder);
    }

    /** 入场数标签：直接写出地址数，分母是「地址数 × 12」，不写出来容易被误读。 */
    public void setEnterLabel(int addrCount) {
        tvSummaryEnterLabel.setText(activity.getString(R.string.summary_enter_label_fmt, addrCount));
    }

    /** 就绪态数值：沿用 applyLocalDefaults 的原口径（今日入场分母这里的 12 与原实现一致，不改为常量）。 */
    public void showReadyValues(int sumEnter, int addrCount, int knownToday,
                                int sumTodayWin, int sumTotalWin, BigInteger sumEarnings) {
        tvSummaryEnter.setText(sumEnter + "/" + (addrCount * 12));
        tvSummaryTodayWin.setText((addrCount > 0 && knownToday == 0)
                ? activity.getString(R.string.common_placeholder) : String.valueOf(sumTodayWin));
        tvSummaryTotalWin.setText(String.valueOf(sumTotalWin));
        tvSummaryPrize.setText(formatToken(sumEarnings));
    }

    /** 首轮链上统计未回来：数值位一律占位（进度由下方细进度条表达），别把占位 0 当真实合计。 */
    public void showPlaceholders() {
        tvSummaryEnter.setText(R.string.common_placeholder);
        tvSummaryTodayWin.setText(R.string.common_placeholder);
        tvSummaryTotalWin.setText(R.string.common_placeholder);
        tvSummaryPrize.setText(R.string.common_placeholder);
    }

    /**
     * 按当前已回填的行重算汇总栏（同步进度由顶部细进度条表达，这里只出数字）。
     *
     * <p>口径：pending/unknown 行整体排除；今日冠军为 -1 的行只不计该列。
     * 今日入场分母固定为「账号数 × 12」（合约每地址每日上限）。</p>
     */
    public void refreshSummary(List<AccountStatsAdapter.AccountStatsItem> rows, int total) {
        int sumEnter = 0, sumTodayWin = 0, sumTotalWin = 0, knownToday = 0;
        BigInteger sumEarnings = BigInteger.ZERO;
        for (AccountStatsAdapter.AccountStatsItem it : rows) {
            if (it.pending || it.unknown) continue;
            sumEnter += it.entriesToday;
            // todayChampion 为 -1 表示该行今日冠军还没查到：不计入合计，也不能显示成 0
            if (it.todayChampion >= 0) {
                sumTodayWin += it.todayChampion;
                knownToday++;
            }
            sumTotalWin += it.totalChampion;
            if (it.totalEarnings != null) sumEarnings = sumEarnings.add(it.totalEarnings);
        }
        tvSummaryEnterLabel.setText(activity.getString(R.string.summary_enter_label_fmt, total));
        // 分母 = 账号数 × 每日上限（合约 MAX_ENTRIES_PER_DAY），不写死 12：
        // 与连打场数的默认值同源，日后合约调整日上限时这里不会先跑偏
        tvSummaryEnter.setText(sumEnter + "/" + (total * ArenaConfig.MAX_ENTRIES_PER_DAY));
        // 一个今日冠军都没拿到时给占位：写 0 会被误读成“今天都没赢”
        tvSummaryTodayWin.setText((total > 0 && knownToday == 0)
                ? activity.getString(R.string.common_placeholder) : String.valueOf(sumTodayWin));
        tvSummaryTotalWin.setText(String.valueOf(sumTotalWin));
        tvSummaryPrize.setText(formatToken(sumEarnings));
    }

    /**
     * 净收益口径（与合约一致）：每场返还 100 本金 + 0.8 安慰奖，夺冠另得 200 甲子俸（60 天释放），
     * 成本是每场 100 门票。甲子俸按全额计入、不做时间折现；算出来为负按 0 显示。
     */
    public static BigInteger calcNetEarnings(ArenaContractApi.PlayerSummary s) {
        BigInteger battles = s.battles != null ? s.battles : BigInteger.ZERO;
        BigInteger championships = s.championships != null ? s.championships : BigInteger.ZERO;
        BigInteger loserPayout = new BigDecimal("100.8").multiply(BigDecimal.TEN.pow(18)).toBigInteger();
        BigInteger jiaziGrant = new BigDecimal("200").multiply(BigDecimal.TEN.pow(18)).toBigInteger();
        BigInteger entryFee = new BigDecimal("100").multiply(BigDecimal.TEN.pow(18)).toBigInteger();
        BigInteger net = battles.multiply(loserPayout)
                .add(championships.multiply(jiaziGrant))
                .subtract(battles.multiply(entryFee));
        return net.signum() < 0 ? BigInteger.ZERO : net;
    }

    /** 金额展示：wei 转 18 位小数并保留 2 位（四舍五入）。 */
    public static String formatToken(BigInteger wei) {
        if (wei == null) return "0.00";
        BigDecimal bd = new BigDecimal(wei)
                .divide(new BigDecimal(BigInteger.TEN.pow(18)), 2, RoundingMode.HALF_UP);
        return bd.toPlainString();
    }
}
