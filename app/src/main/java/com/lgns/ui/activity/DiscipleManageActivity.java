package com.lgns.ui.activity;

import android.content.Intent;

import com.lgns.R;
import com.lgns.manager.ApprenticeBookManager;
import com.lgns.manager.KeyPayerBook;
import com.lgns.model.PayerItem;

/**
 * 门徒管理页：维护批量拜师的名单——每个门徒各自发一笔 bind 交易拜入主师傅门下。
 *
 * <p>与归集/盟主令支付方管理完全同构：这里<b>不录入私钥</b>，只从私钥管理「导入引用」——
 * 表里存 key_id + 展示快照，密文与密码始终只留在私钥管理那一份。区别只在语义：
 * bind 必须由门徒自己的私钥签名，所以这份引用名单就是交易的发起方清单。</p>
 *
 * <p>没有主号概念（拜师的“主”在师傅一侧），也没有改密入口；公共骨架见
 * {@link BaseKeyPayerListActivity}。行尾「转账记录」跳到该门徒的链上转账列表页。</p>
 */
public class DiscipleManageActivity extends BaseKeyPayerListActivity {

    @Override
    protected int getContentLayout() {
        return R.layout.activity_disciple_manage;
    }

    @Override
    protected int getRecyclerId() {
        return R.id.rv_apprentice;
    }

    @Override
    protected KeyPayerBook createBook() {
        return new ApprenticeBookManager(this);
    }

    @Override
    protected boolean keyAlreadyImported(long keyId) {
        return ((ApprenticeBookManager) book).apprenticeKeyExists(keyId);
    }

    @Override
    protected void onRowQuery(PayerItem item) {
        Intent intent = new Intent(this, TransferListActivity.class);
        intent.putExtra(TransferListActivity.EXTRA_ADDRESS, item.address);
        intent.putExtra(TransferListActivity.EXTRA_LABEL, item.label());
        startActivity(intent);
    }

    @Override
    protected int strDeleteTitle() { return R.string.apprentice_delete_title; }

    @Override
    protected int strDeleteMsg() { return R.string.apprentice_delete_msg_fmt; }

    @Override
    protected int strEditTitle() { return R.string.apprentice_edit_title; }

    @Override
    protected int strEditSubtitle() { return R.string.apprentice_edit_subtitle; }

    @Override
    protected int strImportEmpty() { return R.string.apprentice_import_empty; }

    @Override
    protected int strImportNoneSelected() { return R.string.apprentice_import_none_selected; }

    @Override
    protected int strImportSavedFmt() { return R.string.apprentice_import_saved_fmt; }

    @Override
    protected int strImportAllExists() { return R.string.apprentice_import_all_exists; }

    @Override
    protected int strKeyNoAddr() { return R.string.apprentice_key_no_addr; }

    @Override
    protected int strImportStateDone() { return R.string.apprentice_import_state_done; }
}
