package com.lgns.ui.activity;

import android.content.Intent;

import com.lgns.R;
import com.lgns.manager.CollectBookManager;
import com.lgns.manager.KeyPayerBook;
import com.lgns.model.PayerItem;

/**
 * 归集支付方管理页：维护批量归集的出资名单——每个账号把「超出阈值的 fLGNS」交给主接收方。
 *
 * <p>与支付方管理的本质差异：这里<b>不录入私钥</b>，只从私钥管理「导入引用」——
 * 表里存 key_id + 展示快照，密文与密码始终只留在私钥管理那一份，
 * 避免同一把私钥分裂出两套密码后互相解不开。</p>
 *
 * <p>没有主号概念（归集的“主”在接收方一侧），也没有改密入口；
 * 列表交互（分组/拖拽/全选反选/启停）与盟主令支付方管理同构，公共骨架见
 * {@link BaseKeyPayerListActivity}。行尾「转账记录」跳到该地址的链上转账列表页。</p>
 */
public class CollectPayerManageActivity extends BaseKeyPayerListActivity {

    @Override
    protected int getContentLayout() {
        return R.layout.activity_collect_payer_manage;
    }

    @Override
    protected KeyPayerBook createBook() {
        return new CollectBookManager(this);
    }

    @Override
    protected boolean keyAlreadyImported(long keyId) {
        return ((CollectBookManager) book).collectPayerKeyExists(keyId);
    }

    @Override
    protected void onRowQuery(PayerItem item) {
        Intent intent = new Intent(this, TransferListActivity.class);
        intent.putExtra(TransferListActivity.EXTRA_ADDRESS, item.address);
        intent.putExtra(TransferListActivity.EXTRA_LABEL, item.label());
        startActivity(intent);
    }

    @Override
    protected int strDeleteTitle() { return R.string.collect_payer_delete_title; }

    @Override
    protected int strDeleteMsg() { return R.string.collect_payer_delete_msg_fmt; }

    @Override
    protected int strEditTitle() { return R.string.collect_payer_edit_title; }

    @Override
    protected int strEditSubtitle() { return R.string.collect_payer_edit_subtitle; }

    @Override
    protected int strImportEmpty() { return R.string.collect_import_empty; }

    @Override
    protected int strImportNoneSelected() { return R.string.collect_import_none_selected; }

    @Override
    protected int strImportSavedFmt() { return R.string.collect_import_saved_fmt; }

    @Override
    protected int strImportAllExists() { return R.string.collect_import_all_exists; }

    @Override
    protected int strKeyNoAddr() { return R.string.collect_key_no_addr; }

    @Override
    protected int strImportStateDone() { return R.string.collect_import_state_done; }
}
