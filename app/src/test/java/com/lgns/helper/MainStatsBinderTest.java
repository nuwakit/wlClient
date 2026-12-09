package com.lgns.helper;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.math.BigInteger;

import com.lgns.contract.ArenaContractApi;

/**
 * 阶段5 安全网：{@link MainStatsBinder} 从 {@code MainActivity} 拆出的两个纯计算函数。
 *
 * <p>它们不碰任何 View/Context，是统计面板里唯一可脱离 Android 运行时验证的部分：
 * {@code calcNetEarnings} 决定「累计收益」这一列，{@code formatToken} 决定所有金额的展示口径。
 * 拆分成 helper 后行为必须逐字等价，这里锁定既有口径作为回归护栏。</p>
 */
public class MainStatsBinderTest {

    private static ArenaContractApi.PlayerSummary summary(long battles, long championships) {
        ArenaContractApi.PlayerSummary s = new ArenaContractApi.PlayerSummary();
        s.battles = BigInteger.valueOf(battles);
        s.championships = BigInteger.valueOf(championships);
        return s;
    }

    @Test
    public void 空场次净收益为零() {
        assertEquals(BigInteger.ZERO, MainStatsBinder.calcNetEarnings(summary(0, 0)));
    }

    @Test
    public void 每场仅按安慰奖与门票之差计() {
        // 1 场未夺冠：100.8 - 100 = 0.8 个代币 = 0.8e18 wei
        BigInteger expect = new BigInteger("800000000000000000");
        assertEquals(expect, MainStatsBinder.calcNetEarnings(summary(1, 0)));
    }

    @Test
    public void 夺冠额外计入两百甲子俸() {
        // 1 场且 1 冠：0.8e18 + 200e18 = 200.8e18
        BigInteger expect = new BigInteger("200800000000000000000");
        assertEquals(expect, MainStatsBinder.calcNetEarnings(summary(1, 1)));
    }

    @Test
    public void 字段为null按零处理() {
        ArenaContractApi.PlayerSummary s = new ArenaContractApi.PlayerSummary();
        s.battles = null;
        s.championships = null;
        assertEquals(BigInteger.ZERO, MainStatsBinder.calcNetEarnings(s));
    }

    @Test
    public void 金额展示null归零两位小数() {
        assertEquals("0.00", MainStatsBinder.formatToken(null));
        assertEquals("0.00", MainStatsBinder.formatToken(BigInteger.ZERO));
    }

    @Test
    public void 金额展示按十八位换算() {
        assertEquals("1.00", MainStatsBinder.formatToken(BigInteger.TEN.pow(18)));
        assertEquals("1.50", MainStatsBinder.formatToken(new BigInteger("1500000000000000000")));
        assertEquals("100.00", MainStatsBinder.formatToken(new BigInteger("100000000000000000000")));
    }

    @Test
    public void 金额展示保留两位四舍五入() {
        // 1.2345 -> 1.23；1.235 -> 1.24（HALF_UP）
        assertEquals("1.23", MainStatsBinder.formatToken(new BigInteger("1234500000000000000")));
        assertEquals("1.24", MainStatsBinder.formatToken(new BigInteger("1235000000000000000")));
    }
}
