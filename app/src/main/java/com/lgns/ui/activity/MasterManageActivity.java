package com.lgns.ui.activity;

import android.content.Intent;

import com.lgns.R;
import com.lgns.manager.ApprenticeBookManager;
import com.lgns.manager.ReceiverBook;
import com.lgns.model.PayerItem;

/**
 * 师傅管理页：维护批量拜师的目标名单，并指定唯一的「主师傅」。
 *
 * <p>与盟主令接收方管理同构（按地址录入 + 指定主号 + 分组折叠/拖拽/启停），公共骨架见
 * {@link BaseReceiverListActivity}。这里的「主号」是拜师交易的目标地址（bind 的入参），
 * 主号胶囊文案换成「主师傅」。</p>
 *
 * <p>与接收方页的差异：本页多一条「当前主师傅」摘要行（用可选摘要钩子承接），
 * 行尾「查看」跳该师傅的 {@link MasterDiscipleStatsActivity}（徒弟汇总统计）。</p>
 */
public class MasterManageActivity extends BaseReceiverListActivity {

    @Override
    protected int getContentLayout() {
        return R.layout.activity_master_manage;
    }

    @Override
    protected int getRecyclerId() {
        return R.id.rv_master;
    }

    @Override
    protected int getMasterPillText() {
        return R.string.master_pill;
    }

    @Override
    protected ReceiverBook createBook() {
        return new ApprenticeBookManager(this);
    }

    @Override
    protected DialogIds dialogIds() {
        return new DialogIds(
                R.layout.dialog_master_edit,
                R.id.layout_set_master,
                R.id.et_master_address,
                R.id.et_master_code,
                R.id.sp_master_group,
                R.id.cb_set_master,
                R.id.tv_master_err,
                R.id.btn_mst_cancel,
                R.id.btn_mst_save);
    }

    @Override
    protected void onRowQuery(PayerItem item) {
        Intent intent = new Intent(this, MasterDiscipleStatsActivity.class);
        intent.putExtra(MasterDiscipleStatsActivity.EXTRA_ADDRESS, item.address);
        intent.putExtra(MasterDiscipleStatsActivity.EXTRA_LABEL, item.label());
        startActivity(intent);
    }

    // region 主师傅摘要行（本页独有）

    @Override
    protected int getSummaryViewId() {
        return R.id.tv_master_summary;
    }

    @Override
    protected PayerItem loadSummaryMaster() {
        return ((ApprenticeBookManager) book).getMasterMaster();
    }

    @Override
    protected String formatSummary(PayerItem master) {
        return master == null
                ? getString(R.string.master_current_summary_none)
                : getString(R.string.master_current_summary_fmt,
                        master.customCode == null || master.customCode.isEmpty()
                                ? "?" : master.customCode,
                        shortAddr(master.address));
    }

    // endregion

    @Override
    protected int strDeleteTitle() { return R.string.master_delete_title; }

    @Override
    protected int strDeleteMsgFmt() { return R.string.master_delete_msg_fmt; }

    @Override
    protected int strMasterClearedToast() { return R.string.master_cleared_on_delete; }

    @Override
    protected int strAddTitle() { return R.string.master_add_title; }

    @Override
    protected int strEditTitle() { return R.string.master_edit_title; }

    @Override
    protected int strSetMasterDoneToast() { return R.string.master_set_master_done; }
}
