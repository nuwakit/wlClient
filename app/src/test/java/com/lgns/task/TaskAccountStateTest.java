package com.lgns.task;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.fail;

import com.lgns.model.ArenaConfig;

import org.junit.Test;

/**
 * 阶段0 安全网：{@link TaskAccountState} 的持久化不变量。
 *
 * <p>该类是断点续跑的地基——一旦把「已成功/已失败」的终态写进 SP，进程重启就会被
 * 当成待恢复任务重新广播，直接导致重复扣款。故这里锁死「SUCCESS/FAIL 禁止走带参构造」
 * 这一条资金安全红线，后续线程/批量任务重构若破坏它，测试立即报错。</p>
 */
public class TaskAccountStateTest {

    @Test
    public void 默认构造应回到干净的待执行态() {
        TaskAccountState s = new TaskAccountState();
        assertEquals(TaskAccountState.STATUS_IDLE, s.getStatus());
        assertNull("未广播时 txHash 应为 null", s.getTxHash());
        assertNull("未广播时 rawTx 应为 null", s.getRawTx());
        assertEquals(TaskAccountState.OUTCOME_NONE, s.getOutcome());
        assertEquals("链 ID 应取当前配置链", ArenaConfig.CHAIN_ID, s.getChainId());
    }

    @Test
    public void 带参构造应允许Idle与TxSent两种可持久化态() {
        TaskAccountState idle = new TaskAccountState(TaskAccountState.STATUS_IDLE, "0xhash", "0xraw");
        assertEquals(TaskAccountState.STATUS_IDLE, idle.getStatus());
        assertEquals("0xhash", idle.getTxHash());
        assertEquals("0xraw", idle.getRawTx());
        assertEquals(TaskAccountState.OUTCOME_NONE, idle.getOutcome());

        TaskAccountState sent = new TaskAccountState(TaskAccountState.STATUS_TX_SENT, "0xhash", "0xraw");
        assertEquals(TaskAccountState.STATUS_TX_SENT, sent.getStatus());
        assertEquals(ArenaConfig.CHAIN_ID, sent.getChainId());
    }

    @Test
    public void 仅带状态的构造应保留可持久化语义() {
        TaskAccountState sent = new TaskAccountState(TaskAccountState.STATUS_TX_SENT, "0xonly");
        assertEquals(TaskAccountState.STATUS_TX_SENT, sent.getStatus());
        assertEquals("0xonly", sent.getTxHash());
        assertNull("该构造不应写入 rawTx", sent.getRawTx());
    }

    @Test
    public void 带参构造必须拒绝Success防止重复扣款() {
        try {
            new TaskAccountState(TaskAccountState.STATUS_SUCCESS, "0xhash", "0xraw");
            fail("SUCCESS 走带参构造应抛异常，否则会被持久化并在重启后重发");
        } catch (IllegalArgumentException expected) {
            // 预期：拦截写盘
        }
    }

    @Test
    public void 带参构造必须拒绝Fail() {
        try {
            new TaskAccountState(TaskAccountState.STATUS_FAIL, "0xhash", "0xraw");
            fail("FAIL 走带参构造应抛异常");
        } catch (IllegalArgumentException expected) {
            // 预期
        }
    }

    @Test
    public void makeMemOnly应能在内存里表示终态而不触发写盘校验() {
        TaskAccountState ok = TaskAccountState.makeMemOnly(TaskAccountState.STATUS_SUCCESS);
        assertEquals(TaskAccountState.STATUS_SUCCESS, ok.getStatus());
        // 关键：内存终态不会带 rawTx，也就不会被序列化
        assertNull(ok.getRawTx());

        TaskAccountState fail1 = TaskAccountState.makeMemOnly(TaskAccountState.STATUS_FAIL);
        assertEquals(TaskAccountState.STATUS_FAIL, fail1.getStatus());
    }

    @Test
    public void 常量取值应保持稳定供状态机比较() {
        // 这些整型值被序列化进 SP，改动会导致老数据误读，故钉死。
        assertEquals(0, TaskAccountState.STATUS_IDLE);
        assertEquals(1, TaskAccountState.STATUS_TX_SENT);
        assertEquals(2, TaskAccountState.STATUS_SUCCESS);
        assertEquals(3, TaskAccountState.STATUS_FAIL);
        assertSame(TaskAccountState.OUTCOME_NONE, "");
        assertEquals("confirmed", TaskAccountState.OUTCOME_CONFIRMED);
        assertEquals("reverted", TaskAccountState.OUTCOME_REVERTED);
        assertEquals("nonce-consumed", TaskAccountState.OUTCOME_NONCE_CONSUMED);
    }
}
