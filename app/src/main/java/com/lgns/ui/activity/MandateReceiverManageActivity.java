package com.lgns.ui.activity;

import android.content.Intent;

import com.lgns.R;
import com.lgns.manager.MandateBookManager;
import com.lgns.manager.ReceiverBook;
import com.lgns.model.PayerItem;

/**
 * 盟主令接收方管理页：维护批量盟主令的收款名单，并指定唯一的「主接收方」。
 *
 * <p>与师傅管理同构（按地址录入 + 指定主号 + 分组折叠/拖拽/启停），公共骨架见
 * {@link BaseReceiverListActivity}。差异：盟主令是按枚整体转出，<b>没有阈值概念</b>，
 * 也没有本页的主号摘要行；行尾「查看」跳该地址的 {@link MandateStatsActivity}（36 组合分类统计）。</p>
 */
public class MandateReceiverManageActivity extends BaseReceiverListActivity {

    @Override
    protected int getContentLayout() {
        return R.layout.activity_mandate_receiver_manage;
    }

    @Override
    protected int getRecyclerId() {
        return R.id.rv_address;
    }

    @Override
    protected int getMasterPillText() {
        return R.string.mandate_receiver_pill;
    }

    @Override
    protected ReceiverBook createBook() {
        return new MandateBookManager(this);
    }

    @Override
    protected DialogIds dialogIds() {
        return new DialogIds(
                R.layout.dialog_collect_address_edit,
                R.id.layout_master,
                R.id.et_address,
                R.id.et_custom_code,
                R.id.sp_group_no,
                R.id.cb_master,
                R.id.tv_error,
                R.id.btn_cancel,
                R.id.btn_save);
    }

    @Override
    protected void onRowQuery(PayerItem item) {
        Intent intent = new Intent(this, MandateStatsActivity.class);
        intent.putExtra(MandateStatsActivity.EXTRA_ADDRESS, item.address);
        intent.putExtra(MandateStatsActivity.EXTRA_LABEL, item.label());
        startActivity(intent);
    }

    @Override
    protected int strDeleteTitle() { return R.string.mandate_receiver_delete_title; }

    @Override
    protected int strDeleteMsgFmt() { return R.string.mandate_receiver_delete_msg_fmt; }

    @Override
    protected int strMasterClearedToast() { return R.string.mandate_master_cleared_on_delete; }

    @Override
    protected int strAddTitle() { return R.string.mandate_add_title; }

    @Override
    protected int strEditTitle() { return R.string.mandate_edit_title; }

    @Override
    protected int strSetMasterDoneToast() { return R.string.mandate_set_master_done; }
}
