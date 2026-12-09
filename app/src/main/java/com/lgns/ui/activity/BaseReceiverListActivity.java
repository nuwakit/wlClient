package com.lgns.ui.activity;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.lgns.R;
import com.lgns.helper.StatusTipDialog;
import com.lgns.manager.AppLogDbHelper;
import com.lgns.manager.ReceiverBook;
import com.lgns.model.PayerItem;
import com.lgns.ui.adapter.PayerAdapter;
import com.lgns.util.AppExecutors;
import com.lgns.util.Web3AndroidUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 「按地址录入 + 指定唯一主号」型接收方名单管理页公共骨架（阶段3：合并盟主令接收方/师傅两个近亲页）。
 *
 * <p>两页都是「FAB 新增、手工录地址、按编号/分组维护、支持分组折叠 + 拖拽排序 + 批量启停、
 * 编辑弹窗里指定唯一主号（资金去向 / 拜师目标）」的同构列表，视图绑定、数据加载与分组摊平、
 * 拖拽、批量启停、增删改弹窗、地址缩略等逻辑逐字一致，故下沉到本类；子类只提供差异：布局、
 * RecyclerView id、{@link ReceiverBook} 实例、主号胶囊文案、行尾跳转目标、删除/新增/编辑文案，
 * 以及编辑弹窗的布局与全部字段 id（两页弹窗布局不同）。</p>
 *
 * <p>师傅页多一条「当前主师傅」摘要行，用 {@link #getSummaryViewId()}/{@link #loadSummaryMaster()}/
 * {@link #formatSummary(PayerItem)} 三个可选钩子承接，盟主令接收方页不实现即无摘要行。</p>
 *
 * <p>所有默认行为都保持两页重构前逐字一致，未改动业务逻辑与 UI 视觉。</p>
 */
public abstract class BaseReceiverListActivity extends BaseActivity implements PayerAdapter.Listener {

    // region 视图与数据

    protected ReceiverBook book;
    protected PayerAdapter adapter;
    protected RecyclerView rv;
    protected View tvEmpty;
    /** 主号摘要行；子类无摘要时保持 null */
    protected TextView tvSummary;
    protected ItemTouchHelper dragHelper;

    /** 完整行集（分组头 + 接收方行），顺序即分组顺序，用于重建可见列表与落盘排序 */
    protected final List<PayerAdapter.Row> allRows = new ArrayList<>();
    /** 当前可见行集：折叠的分组只保留组头，适配器只读这一份 */
    protected final List<PayerAdapter.Row> visibleRows = new ArrayList<>();
    /** 分组名 → 是否展开；刷新时沿用旧值，新分组默认展开 */
    protected final Map<String, Boolean> expandedMap = new LinkedHashMap<>();
    // 下拉选项：[（不分组）, ...分组名]
    protected final List<String> groupOptions = new ArrayList<>();

    // clearView 时拿不到位置，靠它记住本次拖拽属于哪个分组
    protected String draggingGroup;
    // 主号的 id，缓存后 bind 不必逐条查库
    protected long masterId = -1;

    /** 批量启用切换重入 guard：全选/反选逐条写库，连点会双倍写库 */
    protected volatile boolean bulkRunning = false;

    // endregion

    // region 编辑弹窗字段定位

    /**
     * 编辑弹窗的布局与各控件 id。两页弹窗布局不同（字段 id 完全不同），
     * 用一个 holder 参数化，保存/绑定逻辑即可完全共用。
     */
    protected static final class DialogIds {
        final int layout;         // 弹窗整体布局
        final int masterArea;     // 「设为主号」勾选区容器（新增时隐藏）
        final int address;        // 地址输入
        final int code;           // 编号输入
        final int group;          // 分组下拉
        final int cbMaster;       // 主号勾选框
        final int error;          // 错误提示
        final int cancel;         // 取消按钮
        final int save;           // 保存按钮

        DialogIds(int layout, int masterArea, int address, int code, int group,
                  int cbMaster, int error, int cancel, int save) {
            this.layout = layout;
            this.masterArea = masterArea;
            this.address = address;
            this.code = code;
            this.group = group;
            this.cbMaster = cbMaster;
            this.error = error;
            this.cancel = cancel;
            this.save = save;
        }
    }

    // endregion

    // region 子类差异钩子

    /** 页面布局 */
    protected abstract int getContentLayout();

    /** 列表 RecyclerView 的 id（盟主令接收方为 rv_address，师傅为 rv_master） */
    protected abstract int getRecyclerId();

    /** 主号胶囊文案（如「主接收方」「主师傅」） */
    @StringRes
    protected abstract int getMasterPillText();

    /** 构造并返回本页的接收方数据层 */
    protected abstract ReceiverBook createBook();

    /** 编辑弹窗的布局与字段 id */
    protected abstract DialogIds dialogIds();

    /** 行尾「查看」跳转 */
    protected abstract void onRowQuery(PayerItem item);

    @StringRes protected abstract int strDeleteTitle();
    /** 删除确认文案（1 个参数：行标签 label） */
    @StringRes protected abstract int strDeleteMsgFmt();
    /** 删的正是主号时的额外提示（请重新指定） */
    @StringRes protected abstract int strMasterClearedToast();
    @StringRes protected abstract int strAddTitle();
    @StringRes protected abstract int strEditTitle();
    /** 切主号成功 toast */
    @StringRes protected abstract int strSetMasterDoneToast();

    /** 主号摘要视图 id；返回 0 表示本页无摘要行（盟主令接收方页） */
    protected int getSummaryViewId() { return 0; }

    /** 读取用于摘要展示的主号记录；仅在 {@link #getSummaryViewId()} 非 0 时被调用 */
    protected PayerItem loadSummaryMaster() { return null; }

    /** 把主号记录渲染成摘要文案；仅在 {@link #getSummaryViewId()} 非 0 时被调用 */
    protected String formatSummary(PayerItem master) { return ""; }

    // endregion

    // region 生命周期

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(getContentLayout());
        book = createBook();

        rv = findViewById(getRecyclerId());
        tvEmpty = findViewById(R.id.tv_empty);
        int summaryId = getSummaryViewId();
        tvSummary = summaryId != 0 ? findViewById(summaryId) : null;

        groupOptions.add(getString(R.string.addr_group_none));

        findViewById(R.id.btn_back).setOnClickListener(v -> onBackPressed());
        // 全局全选/反选：作用于所有接收方；分组级入口在组头上，同一套执行链路
        findViewById(R.id.bulk_sel_all).setOnClickListener(v -> applyBulkEnabled(null, true));
        findViewById(R.id.bulk_invert).setOnClickListener(v -> applyBulkEnabled(null, false));

        adapter = new PayerAdapter(this, visibleRows, allRows, expandedMap);
        adapter.setMasterPillText(getString(getMasterPillText()));
        rv.setLayoutManager(new LinearLayoutManager(this));
        rv.setAdapter(adapter);
        attachDrag();

        FloatingActionButton fab = findViewById(R.id.fab_add);
        fab.setOnClickListener(v -> showAddDialog());
    }

    @Override
    protected void onResume() {
        super.onResume();
        loadData();
    }

    // endregion

    // region 数据加载

    /**
     * 后台加载接收方列表：读记录 → 按分组切块 → 切回 UI 线程换数据并刷主号摘要。
     *
     * <p>分组规则两页一致：只列分组表里真实存在的组，空分组不占位置，
     * 组名失效的记录归入「未分组」；展开态沿用上一次的快照。</p>
     */
    protected void loadData() {
        // 展开状态在 UI 线程快照，后台线程不直接读会被 toggle 并发修改的集合
        final Map<String, Boolean> prevExpanded = new LinkedHashMap<>(expandedMap);
        final boolean wantSummary = tvSummary != null;
        AppExecutors.get().networkIO().execute(() -> {
            List<PayerItem> data = book.loadReceiverList();
            List<String> groups = AppLogDbHelper.getInstance(this).queryAllGroups();
            long id = book.getReceiverMasterId();
            PayerItem summaryMaster = wantSummary ? loadSummaryMaster() : null;

            Map<String, List<PayerItem>> groupMap = new LinkedHashMap<>();
            for (String g : groups) groupMap.put(g, new ArrayList<>());
            List<PayerItem> ungrouped = new ArrayList<>();
            for (PayerItem it : data) {
                String g = it.groupNo == null ? "" : it.groupNo;
                if (!g.isEmpty() && groupMap.containsKey(g)) {
                    groupMap.get(g).add(it);
                } else {
                    ungrouped.add(it);
                }
            }

            List<PayerAdapter.Row> newAll = new ArrayList<>();
            Map<String, Boolean> newExpanded = new LinkedHashMap<>();
            for (Map.Entry<String, List<PayerItem>> me : groupMap.entrySet()) {
                if (me.getValue().isEmpty()) continue;   // 空分组不占位置
                newAll.add(PayerAdapter.Row.header(me.getKey()));
                Boolean prev = prevExpanded.get(me.getKey());
                newExpanded.put(me.getKey(), prev != null ? prev : true);
                for (PayerItem it : me.getValue()) {
                    newAll.add(PayerAdapter.Row.item(me.getKey(), it));
                }
            }
            if (!ungrouped.isEmpty()) {
                String name = getString(R.string.common_ungrouped);
                newAll.add(PayerAdapter.Row.header(name));
                Boolean prev = prevExpanded.get(name);
                newExpanded.put(name, prev != null ? prev : true);
                for (PayerItem it : ungrouped) {
                    newAll.add(PayerAdapter.Row.item(name, it));
                }
            }

            final long fMasterId = id;
            final String fSummary = wantSummary ? formatSummary(summaryMaster) : null;
            final List<String> fGroupNames = new ArrayList<>(groups);

            runOnUiThread(() -> {
                if (isFinishing()) return;
                allRows.clear();
                allRows.addAll(newAll);
                expandedMap.clear();
                expandedMap.putAll(newExpanded);
                groupOptions.clear();
                groupOptions.add(getString(R.string.addr_group_none));
                groupOptions.addAll(fGroupNames);

                masterId = fMasterId;
                adapter.setMasterId(fMasterId);
                rebuildVisibleRows();
                adapter.notifyDataSetChanged();

                boolean empty = allRows.isEmpty();
                tvEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
                rv.setVisibility(empty ? View.GONE : View.VISIBLE);
                if (tvSummary != null) tvSummary.setText(fSummary);
            });
        });
    }

    /** 按展开态把完整行集摊平成可见行集：分组标题常驻，组内行只在展开时进入 */
    protected void rebuildVisibleRows() {
        visibleRows.clear();
        String currentGroup = null;
        boolean currentExpanded = false;
        for (PayerAdapter.Row r : allRows) {
            if (r.type == PayerAdapter.Row.TYPE_HEADER) {
                currentGroup = r.groupName;
                currentExpanded = expandedMap.getOrDefault(currentGroup, false);
                visibleRows.add(r);          // 分组标题常驻
            } else if (currentExpanded) {
                visibleRows.add(r);
            }
        }
    }

    // endregion

    // region 列表交互回调

    /** 点击分组标题：切换展开态后重建可见列表（只改内存，不落盘） */
    @Override
    public void onToggleGroup(String groupName) {
        boolean open = expandedMap.getOrDefault(groupName, false);
        expandedMap.put(groupName, !open);
        rebuildVisibleRows();
        adapter.notifyDataSetChanged();
    }

    /** 组级全选 / 反选：groupName 由适配器传入，非空 */
    @Override
    public void onGroupBatch(String groupName, boolean selectAll) {
        applyBulkEnabled(groupName, selectAll);
    }

    /**
     * 批量启用切换（全选/反选）：groupName 为 null 时作用全部分组。
     * 主号也参与切换——它停用后批量交易会回落到第一个启用行，由批量页兜底提示。
     */
    protected void applyBulkEnabled(String groupName, boolean selectAll) {
        if (bulkRunning) {
            Toast.makeText(this, R.string.bulk_running_hint, Toast.LENGTH_SHORT).show();
            return;
        }
        final List<PayerItem> targets = new ArrayList<>();
        for (PayerAdapter.Row r : allRows) {
            if (r.type != PayerAdapter.Row.TYPE_ITEM || r.item == null) continue;
            if (groupName != null && !groupName.equals(r.groupName)) continue;
            targets.add(r.item);
        }
        if (targets.isEmpty()) {
            Toast.makeText(this, R.string.bulk_no_target, Toast.LENGTH_SHORT).show();
            return;
        }
        bulkRunning = true;
        AppExecutors.get().networkIO().execute(() -> {
            boolean failed = false;
            for (PayerItem it : targets) {
                boolean want = selectAll || !it.enabled;
                if (it.enabled == want) continue;
                try {
                    book.setReceiverEnabled(it.id, want);
                    it.enabled = want;
                } catch (Exception e) {
                    failed = true;
                }
            }
            final boolean fFailed = failed;
            runOnUiThread(() -> {
                bulkRunning = false;
                if (fFailed) {
                    Toast.makeText(this, R.string.toast_enabled_save_failed, Toast.LENGTH_SHORT).show();
                }
                loadData();   // 重拉一次：开关与摘要都以库里真实值为准
            });
        });
    }

    protected void attachDrag() {
        ItemTouchHelper.SimpleCallback cb = new ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
            @Override
            public boolean isLongPressDragEnabled() {
                return true;
            }

            @Override
            public boolean onMove(@NonNull RecyclerView recyclerView,
                                  @NonNull RecyclerView.ViewHolder vh,
                                  @NonNull RecyclerView.ViewHolder target) {
                int from = vh.getAdapterPosition();
                int to = target.getAdapterPosition();
                if (from < 0 || to < 0) return false;
                if (from >= visibleRows.size() || to >= visibleRows.size()) return false;
                PayerAdapter.Row a = visibleRows.get(from);
                PayerAdapter.Row b = visibleRows.get(to);
                if (a.type != PayerAdapter.Row.TYPE_ITEM || b.type != PayerAdapter.Row.TYPE_ITEM) {
                    return false;
                }
                if (!a.groupName.equals(b.groupName)) return false;   // 跨组拖拽不生效

                draggingGroup = a.groupName;
                Collections.swap(visibleRows, from, to);
                // 完整列表同步交换，否则折叠再展开会跳回旧顺序
                int fa = allRows.indexOf(a);
                int fb = allRows.indexOf(b);
                if (fa >= 0 && fb >= 0) Collections.swap(allRows, fa, fb);
                adapter.notifyItemMoved(from, to);
                return true;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder vh, int direction) { }

            @Override
            public void clearView(@NonNull RecyclerView recyclerView, @NonNull RecyclerView.ViewHolder vh) {
                super.clearView(recyclerView, vh);
                if (draggingGroup == null) return;
                draggingGroup = null;
                saveSortOrder();
            }
        };
        dragHelper = new ItemTouchHelper(cb);
        dragHelper.attachToRecyclerView(rv);
    }

    /** 按完整列表顺序整体落库：组内顺序正确，全局顺序也稳定 */
    protected void saveSortOrder() {
        List<Long> ids = new ArrayList<>();
        for (PayerAdapter.Row r : allRows) {
            if (r.type == PayerAdapter.Row.TYPE_ITEM) ids.add(r.item.id);
        }
        AppExecutors.get().networkIO().execute(() -> book.saveReceiverSortOrder(ids));
    }

    @Override
    public void onStartDrag(RecyclerView.ViewHolder holder) {
        if (dragHelper != null) dragHelper.startDrag(holder);
    }

    /** 行内编辑按钮：直接用当前行数据打开编辑弹窗，不需要重新查库 */
    @Override
    public void onEdit(PayerItem item) {
        if (item != null) showEditDialog(item);
    }

    /** 行尾「查看」图标：跳转目标由子类决定 */
    @Override
    public void onQueryTransfers(PayerItem item) {
        if (item == null || item.address == null || item.address.isEmpty()) {
            Toast.makeText(this, R.string.txn_no_address, Toast.LENGTH_SHORT).show();
            return;
        }
        onRowQuery(item);
    }

    /** 删除前二次确认；删的是主号时额外提示「请重新指定」，删完重拉列表 */
    @Override
    public void onDelete(PayerItem item) {
        if (item == null) return;
        final boolean wasMaster = item.id == masterId;
        StatusTipDialog.showDanger(this, StatusTipDialog.TONE_WARN,
                R.drawable.ic_delete_warn_svg,
                getString(strDeleteTitle()),
                getString(strDeleteMsgFmt(), item.label()),
                getString(R.string.payer_delete_confirm_btn),
                () -> AppExecutors.get().networkIO().execute(() -> {
                    book.deleteReceiver(item.id);
                    runOnUiThread(() -> {
                        Toast.makeText(this, wasMaster
                                ? strMasterClearedToast()
                                : R.string.toast_key_deleted, Toast.LENGTH_SHORT).show();
                        loadData();
                    });
                }),
                getString(R.string.btn_cancel), null);
    }

    /**
     * 启用开关：先改内存（界面立即响应），再后台落库；
     * 失败则回滚内存并刷新行，避免出现「界面显示已启用、库里其实没开」的分歧。
     */
    @Override
    public void onToggle(PayerItem item, boolean enabled) {
        final boolean previous = item.enabled;
        item.enabled = enabled;
        AppExecutors.get().networkIO().execute(() -> {
            boolean ok = true;
            try {
                book.setReceiverEnabled(item.id, enabled);
            } catch (Exception e) {
                ok = false;
            }
            if (ok) return;
            runOnUiThread(() -> {
                // 落库失败：内存与 UI 一起回滚，避免“界面开了但库里没开”
                item.enabled = previous;
                adapter.notifyDataSetChanged();
                Toast.makeText(this, R.string.toast_enabled_save_failed, Toast.LENGTH_SHORT).show();
            });
        });
    }

    // endregion

    // region 新增与编辑

    /** 新增接收方弹窗：主号勾选隐藏——库里没有主号时第一条自动成为主号 */
    protected void showAddDialog() {
        DialogIds ids = dialogIds();
        View view = LayoutInflater.from(this).inflate(ids.layout, null);
        ((TextView) view.findViewById(R.id.tv_title)).setText(strAddTitle());
        view.findViewById(ids.masterArea).setVisibility(View.GONE);
        openEditDialogCommon(view, null);
    }

    /** 编辑接收方弹窗：显示「设为主号」勾选，勾选变化即时落 META */
    protected void showEditDialog(PayerItem item) {
        DialogIds ids = dialogIds();
        View view = LayoutInflater.from(this).inflate(ids.layout, null);
        ((TextView) view.findViewById(R.id.tv_title)).setText(strEditTitle());
        // 布局里勾选区默认 gone（新增时不显示），编辑时必须显式亮出来
        view.findViewById(ids.masterArea).setVisibility(View.VISIBLE);
        EditText etAddress = view.findViewById(ids.address);
        EditText etCode = view.findViewById(ids.code);
        etAddress.setText(item.address != null ? item.address : "");
        etCode.setText(item.customCode != null ? item.customCode : "");
        CheckBox cbMaster = view.findViewById(ids.cbMaster);
        cbMaster.setChecked(masterId == item.id);
        openEditDialogCommon(view, item);
    }

    /**
     * 新增/编辑共用绑定与保存：item 为 null 表示新增。
     *
     * <p>编号重名与地址查重都在保存前拦下——地址重复会让批量交易「按地址对行」串号。
     * 原分组已被删除时把旧组名补进下拉，否则默认选中第 0 项会静默换组。</p>
     */
    protected void openEditDialogCommon(View view, PayerItem item) {
        DialogIds ids = dialogIds();
        EditText etAddress = view.findViewById(ids.address);
        EditText etCode = view.findViewById(ids.code);
        Spinner spGroup = view.findViewById(ids.group);
        CheckBox cbMaster = view.findViewById(ids.cbMaster);
        TextView tvError = view.findViewById(ids.error);

        final List<String> options = new ArrayList<>(groupOptions);
        ArrayAdapter<String> ga = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, options);
        ga.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spGroup.setAdapter(ga);

        String g = item == null || item.groupNo == null ? "" : item.groupNo;
        int idx;
        if (g.isEmpty()) {
            idx = 0;   // 未分组：落到下拉第一项（不分组）
        } else {
            idx = options.indexOf(g);
            if (idx < 0) {
                options.add(g);
                ga.notifyDataSetChanged();
                idx = options.size() - 1;
            }
        }
        spGroup.setSelection(idx);

        AlertDialog dialog = new AlertDialog.Builder(this, R.style.AppDialog)
                .setView(view)
                .create();
        dialog.show();

        view.findViewById(ids.cancel).setOnClickListener(v -> dialog.dismiss());
        view.findViewById(ids.save).setOnClickListener(v -> {
            String addr = etAddress.getText().toString().trim();
            String code = etCode.getText().toString().trim();
            if (code.length() > 10) {
                tvError.setVisibility(View.VISIBLE);
                tvError.setText(R.string.err_custom_code_too_long);
                return;
            }
            if (!code.isEmpty() && isCodeUsed(code, item == null ? -1 : item.id)) {
                tvError.setVisibility(View.VISIBLE);
                tvError.setText(R.string.err_custom_code_duplicated);
                return;
            }
            int pos = spGroup.getSelectedItemPosition();
            final String groupNo = (pos <= 0 || pos >= options.size()) ? "" : options.get(pos);
            final boolean isMaster = cbMaster.getVisibility() == View.VISIBLE && cbMaster.isChecked();
            tvError.setVisibility(View.GONE);
            AppExecutors.get().networkIO().execute(() -> {
                try {
                    long savedId;
                    if (item == null) {
                        savedId = book.addReceiver(code, groupNo, addr).id;
                    } else {
                        book.updateReceiver(item.id, code, groupNo, addr);
                        savedId = item.id;
                    }
                    // 主号只在编辑弹窗里指定：勾选切主号，取消勾选且原本是主号则清空
                    if (item != null) {
                        if (isMaster && masterId != savedId) {
                            book.setReceiverMasterId(savedId);
                        } else if (!isMaster && masterId == savedId) {
                            book.setReceiverMasterId(-1);
                        }
                    }
                    runOnUiThread(() -> {
                        if (item != null && isMaster && masterId != savedId) {
                            Toast.makeText(this, strSetMasterDoneToast(), Toast.LENGTH_SHORT).show();
                        }
                        dialog.dismiss();
                        loadData();
                    });
                } catch (Exception e) {
                    final String msg = Web3AndroidUtil.safeMessage(e);
                    runOnUiThread(() -> {
                        tvError.setVisibility(View.VISIBLE);
                        tvError.setText(msg);
                    });
                }
            });
        });
    }

    /** 编号不能重名，否则批量明细按编号匹配时会串号 */
    protected boolean isCodeUsed(String code, long excludeId) {
        for (PayerItem e : book.loadReceiverList()) {
            if (e.id != excludeId && code.equals(e.customCode)) return true;
        }
        return false;
    }

    // endregion

    // region 辅助方法

    /** 地址缩略：与主界面账号行同口径，0x1234...abcd */
    protected String shortAddr(String addr) {
        if (addr == null || addr.isEmpty()) return getString(R.string.key_addr_unknown);
        if (addr.length() > 10) {
            return addr.substring(0, 6) + "..." + addr.substring(addr.length() - 4);
        }
        return addr;
    }

    // endregion
}
