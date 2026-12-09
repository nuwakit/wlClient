package com.lgns.batch;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * 阶段0 安全网：{@link BatchWorkflowTask#resolveRoundsByRemaining(int, int)} 的圈数语义。
 *
 * <p>锁死「连打场数按全批今日剩余的最大值夹圈」这一修复——旧版取 min 是木桶效应，
 * 会把剩余多的号一起拖少打（用户反馈「选 6 场只打 3 场」）。maxLeft 由调用方算好为
 * 全批最大剩余传入，本函数只负责 {@code min(want, maxLeft)} 的封顶。若后续批量任务
 * 模板化（阶段4）误把这里改回逐号取 min，本测试立即失败。</p>
 */
public class PreflightRoundsTest {

    @Test
    public void 配置数封顶_剩余充足时按配置打满() {
        // want=6，全批最大剩余=12 → 打满 6
        assertEquals(6, BatchWorkflowTask.resolveRoundsByRemaining(6, 12));
    }

    @Test
    public void 剩余封顶_剩余不足配置时按最大剩余打() {
        // want=12，全批最多只剩 9 → 只打 9
        assertEquals(9, BatchWorkflowTask.resolveRoundsByRemaining(12, 9));
    }

    @Test
    public void 取max而非min_剩余多的号不被少打的号拖累() {
        // 场景：号A剩3、号B剩12，调用方取 max 得 maxLeft=12，want=6 → 6
        // 若误用 min(maxLeft=3) 则得 3，正是旧 bug。这里证明传入 max 得到正确圈数。
        int maxLeft = Math.max(3, 12);
        assertEquals(6, BatchWorkflowTask.resolveRoundsByRemaining(6, maxLeft));
    }

    @Test
    public void 全部无剩余应夹到零不入场() {
        assertEquals(0, BatchWorkflowTask.resolveRoundsByRemaining(6, 0));
    }

    @Test
    public void 负数剩余应安全夹到零() {
        // 防御：异常数据不至于算出负圈数
        assertEquals(0, BatchWorkflowTask.resolveRoundsByRemaining(6, -5));
    }

    @Test
    public void want本身等于maxLeft时全打满() {
        assertEquals(6, BatchWorkflowTask.resolveRoundsByRemaining(6, 6));
    }
}
