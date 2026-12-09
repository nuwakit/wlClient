package com.lgns.ui.activity;

import android.graphics.Color;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.lgns.R;
import com.lgns.contract.ArenaContractApi;
import com.lgns.model.ArenaConfig;
import com.lgns.util.Web3AndroidUtil;

import org.web3j.protocol.Web3j;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 盟主令 36 组合分类统计页（接收方 / 支付方行尾「查看」进入，只读）。
 *
 * <p>后台 {@code ownedPage} 枚举该地址全部盟主令 tokenId → 逐枚 {@code appearance} 取（玉色,挂件）→
 * 聚合成 6×6 计数网格（行＝玉色、列＝挂件）；单元格按自身枚数达 15/28/36 熔炼门槛用绿/橙/红显眼背景标注。
 * 点格子按「同玉色整行 ∪ 同挂件整列」十字选中，下方「同炉共铸」按钮做本地选组预览（不发链上交易）。</p>
 *
 * <p>三态严格区分、不伪造：{@code ownedPage} 失败 → 失败态；持有 0 枚 → 空态；个别 appearance
 * 取不到计入「外观未取到 N 枚」提示，不静默丢枚、也不并入网格。查询在后台线程，离页结果作废。</p>
 */
public class MandateStatsActivity extends BaseActivity {

    public static final String EXTRA_ADDRESS = "extra_mandate_stats_address";
    public static final String EXTRA_LABEL = "extra_mandate_stats_label";

    private String address;
    private String label;

    private ProgressBar pbLoading;
    private android.widget.TableLayout gridTable;
    private View svResult, layoutEmpty;
    private TextView tvSubtitle, tvTotal, tvAppearancePending, tvEmptyTitle, tvEmptyMsg;

    private final AtomicInteger loadSeq = new AtomicInteger();
    private volatile boolean destroyed = false;

    /** 当前加载的网格数据；anchors=用户点选的锢点格，共铸范围=各锢点「同行∪同列」的并集 */
    private ArenaContractApi.MandateGrid currentGrid;
    private final java.util.Set<String> anchors = new java.util.HashSet<>();
    private TextView btnFuse;

    /** 单元格尺寸（dp）：列宽自适应内容并给最小宽，保证千分位数字（如 1,315）放得下 */
    private static final int CELL_MIN_W_DP = 64;
    private static final int CELL_H_DP = 44;
    private static final int HEAD_MIN_W_DP = 56;
    /** 熔炼门槛：单格自身枚数达 15/28/36 用绿/橙/红三档显眼背景标注 */
    private static final int THRESH_15 = 15, THRESH_28 = 28, THRESH_36 = 36;
    private static final int TIER15_BG = 0xFF2E7D32;
    private static final int TIER28_BG = 0xFFEF6C00;
    private static final int TIER36_BG = 0xFFC62828;
    /** 普通浅灰底 / 深灰字，0 值更淡；选中态加蓝色描边 */
    private static final int NORMAL_BG = 0xFFEDEFE9;
    private static final int NORMAL_FG = 0xFF445049;
    private static final int ZERO_BG = 0xFFF6F7F3;
    private static final int ZERO_FG = 0xFFC2CAC4;
    private static final int SELECT_BG = 0xFF1565C0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_mandate_stats);

        address = getIntent().getStringExtra(EXTRA_ADDRESS);
        label = getIntent().getStringExtra(EXTRA_LABEL);

        pbLoading = findViewById(R.id.pb_loading);
        gridTable = findViewById(R.id.grid_table);
        svResult = findViewById(R.id.sv_result);
        layoutEmpty = findViewById(R.id.layout_empty);
        tvSubtitle = findViewById(R.id.tv_subtitle);
        tvTotal = findViewById(R.id.tv_total);
        tvAppearancePending = findViewById(R.id.tv_appearance_pending);
        tvEmptyTitle = findViewById(R.id.tv_empty_title);
        tvEmptyMsg = findViewById(R.id.tv_empty_msg);
        btnFuse = findViewById(R.id.btn_fuse);
        if (btnFuse != null) btnFuse.setOnClickListener(v -> showFusePreview());
        updateFuseButton();

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        tvSubtitle.setText(getString(R.string.mandate_stats_subtitle_fmt,
                label == null || label.isEmpty() ? shortAddr(address) : label));

        loadData();
    }

    private void loadData() {
        final int seq = loadSeq.incrementAndGet();
        pbLoading.setVisibility(View.VISIBLE);
        svResult.setVisibility(View.GONE);
        layoutEmpty.setVisibility(View.GONE);
        com.lgns.util.AppExecutors.get().networkIO().execute(() -> {
            ArenaContractApi.MandateGrid grid = null;
            boolean dialFail = false;
            Web3j web3j = null;
            try {
                web3j = Web3AndroidUtil.dialAny();
                grid = ArenaContractApi.callMandateGrid(web3j, address);
            } catch (Exception e) {
                dialFail = true;
            } finally {
                if (web3j != null) {
                    try { web3j.shutdown(); } catch (Exception ignored) { }
                }
            }
            final ArenaContractApi.MandateGrid fGrid = grid;
            final boolean fDialFail = dialFail;
            runOnUiThread(() -> {
                if (destroyed || seq != loadSeq.get()) return;
                pbLoading.setVisibility(View.GONE);
                if (fDialFail || fGrid == null) {
                    showEmpty(getString(R.string.mandate_stats_failed_title),
                            getString(R.string.mandate_stats_failed_fmt,
                                    getString(R.string.common_error)));
                    return;
                }
                if (fGrid.tokenIds.isEmpty()) {
                    showEmpty(getString(R.string.mandate_stats_empty_title),
                            getString(R.string.mandate_stats_empty_msg));
                    return;
                }
                currentGrid = fGrid;
                anchors.clear();
                renderGrid();
                updateFuseButton();
                tvTotal.setText(getString(R.string.mandate_stats_total_fmt, fGrid.tokenIds.size()));
                if (fGrid.appearanceFailed > 0) {
                    tvAppearancePending.setVisibility(View.VISIBLE);
                    tvAppearancePending.setText(getString(R.string.mandate_stats_appearance_pending)
                            + "（" + getString(R.string.mandate_stats_pending_ids_fmt, fGrid.appearanceFailed) + "）");
                } else {
                    tvAppearancePending.setVisibility(View.GONE);
                }
                svResult.setVisibility(View.VISIBLE);
            });
        });
    }

    /** 渲染 36 宫格：表头 + 计数格；单格枚数达 15/28/36 用绿/橙/红背景，被点选的格子整格变选中背景色 */
    private void renderGrid() {
        gridTable.removeAllViews();
        String[] jade = ArenaConfig.MANDATE_JADE_NAMES;
        String[] pendant = ArenaConfig.MANDATE_PENDANT_NAMES;
    
        // 表头行：左上角标【玉色 / 挂件】+ 6 个挂件名
        android.widget.TableRow header = new android.widget.TableRow(this);
        header.addView(makeHeadCell(getString(R.string.mandate_stats_corner), HEAD_MIN_W_DP));
        for (String p : pendant) header.addView(makeHeadCell(p, CELL_MIN_W_DP));
        gridTable.addView(header);
    
        // 6 个数据行：首列玉色名 + 6 个可点击计数格
        for (int i = 0; i < 6; i++) {
            android.widget.TableRow row = new android.widget.TableRow(this);
            row.addView(makeHeadCell(jade[i], HEAD_MIN_W_DP));
            for (int j = 0; j < 6; j++) {
                String k = ArenaContractApi.MandateGrid.cellKey(i, j);
                row.addView(makeCountCell(currentGrid.counts[i][j],
                        anchors.contains(k), i, j));
            }
            gridTable.addView(row);
        }
    }
    
    // 选中即单格（原十字扩展已按需求取消）：共铸范围直接取 anchors 选中格集合
    
    /** 点击格子：单选—选中该格并取消其余；再次点击已选格则取消。随后重绘并刷新按钮 */
    private void toggleAnchor(int i, int j) {
        String k = ArenaContractApi.MandateGrid.cellKey(i, j);
        boolean wasSelected = anchors.contains(k);
        anchors.clear();
        if (!wasSelected) anchors.add(k);
        renderGrid();
        updateFuseButton();
    }
    
    /** 「同炉共铸」按钮可用性：未选任何格禁用（半透明） */
    private void updateFuseButton() {
        if (btnFuse == null) return;
        boolean enabled = !anchors.isEmpty();
        btnFuse.setEnabled(enabled);
        btnFuse.setAlpha(enabled ? 1f : 0.4f);
    }
    
    /** 表头单元格：无底色、深灰居中文字；左上角标（含“/”）用更淡的灰色 */
    private TextView makeHeadCell(String text, int minWdp) {
        TextView tv = new TextView(this);
        android.widget.TableRow.LayoutParams lp = new android.widget.TableRow.LayoutParams(
                android.widget.TableRow.LayoutParams.WRAP_CONTENT, dp(CELL_H_DP));
        lp.setMargins(dp(1), dp(2), dp(1), dp(2));
        tv.setLayoutParams(lp);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTextColor(Color.parseColor(text.indexOf('/') >= 0 ? "#FF9AA7A0" : "#FF5A6B62"));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(3), 0, dp(3), 0);
        return tv;
    }
    
    /** 计数单元格：千分位；被点选的格子整格变选中背景色，未选则按单格枚数落档（≥36红/≥28橙/≥15绿/其余浅灰/0淡显） */
    private TextView makeCountCell(int count, boolean selected, int i, int j) {
        TextView tv = new TextView(this);
        android.widget.TableRow.LayoutParams lp = new android.widget.TableRow.LayoutParams(
                android.widget.TableRow.LayoutParams.WRAP_CONTENT, dp(CELL_H_DP));
        lp.setMargins(dp(1), dp(2), dp(1), dp(2));
        tv.setLayoutParams(lp);
        tv.setText(formatCount(count));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(2), 0, dp(2), 0);
    
        int bg, fg = NORMAL_FG;
        boolean strong = false;
        if (selected) { bg = SELECT_BG; fg = Color.WHITE; strong = true; }
        else if (count >= THRESH_36) { bg = TIER36_BG; fg = Color.WHITE; strong = true; }
        else if (count >= THRESH_28) { bg = TIER28_BG; fg = Color.WHITE; strong = true; }
        else if (count >= THRESH_15) { bg = TIER15_BG; fg = Color.WHITE; strong = true; }
        else if (count <= 0) { bg = ZERO_BG; fg = ZERO_FG; }
        else { bg = NORMAL_BG; }
        tv.setTextColor(fg);
        if (strong) tv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(bg);
        d.setCornerRadius(dp(8));
        if (selected) d.setStroke(dp(2), Color.parseColor("#FF0D47A1"));
        tv.setBackground(d);
    
        final int fi = i, fj = j;
        tv.setOnClickListener(v -> toggleAnchor(fi, fj));
        return tv;
    }
    
    /** 千分位格式化（对标官方图 1,315 这类写法）；固定 Locale 避免地区分隔符差异 */
    private String formatCount(int count) {
        return String.format(Locale.US, "%,d", count);
    }
    
    /** 同炉共铸本地预览：列出每个选中格子对应的盟主令枚数、合计与达到的熔炼档位；不发任何链上交易 */
    private void showFusePreview() {
        if (currentGrid == null || anchors.isEmpty()) return;
        String[] jade = ArenaConfig.MANDATE_JADE_NAMES;
        String[] pendant = ArenaConfig.MANDATE_PENDANT_NAMES;
        java.util.List<String> keys = new ArrayList<>(anchors);
        Collections.sort(keys);
        int comboCount = 0, total = 0;
        StringBuilder sb = new StringBuilder();
        for (String k : keys) {
            int sep = k.indexOf('_');
            int i = Integer.parseInt(k.substring(0, sep));
            int j = Integer.parseInt(k.substring(sep + 1));
            int c = currentGrid.counts[i][j];
            comboCount++;
            total += c;
            sb.append(jade[i]).append("·").append(pendant[j]).append("  ")
              .append(formatCount(c)).append(" 枚\n");
        }
        String tier;
        if (total >= THRESH_36) tier = getString(R.string.mandate_fuse_tier_36);
        else if (total >= THRESH_28) tier = getString(R.string.mandate_fuse_tier_28);
        else if (total >= THRESH_15) tier = getString(R.string.mandate_fuse_tier_15);
        else tier = getString(R.string.mandate_fuse_tier_none, total);
        String body = sb.length() == 0 ? getString(R.string.mandate_fuse_preview_empty) : sb.toString();
        String msg = getString(R.string.mandate_fuse_preview_body_fmt, comboCount, total, tier)
                + "\n\n" + body + getString(R.string.mandate_fuse_local_note);
        new android.app.AlertDialog.Builder(this)
                .setTitle(R.string.mandate_fuse_preview_title)
                .setMessage(msg)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void showEmpty(String title, String msg) {
        svResult.setVisibility(View.GONE);
        layoutEmpty.setVisibility(View.VISIBLE);
        tvEmptyTitle.setText(title);
        tvEmptyMsg.setText(msg);
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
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
