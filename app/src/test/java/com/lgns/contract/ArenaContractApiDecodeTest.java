package com.lgns.contract;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigInteger;

/**
 * 阶段0 安全网：{@link ArenaContractApi} 的手动 ABI hex 解码。
 *
 * <p>项目用手动按 64 hex 切字替代 web3j 的 FunctionReturnDecoder（后者在 API 24 崩溃），
 * 字段顺序错位一格就会让「今日剩余场次」读成别的数——正是「连打场数」类 bug 的源头。
 * 这里锁定 playerSummary 的 16 字偏移，尤其 entriesRemainingToday(第 12 字) 与
 * seatedInCurrentRound(第 15 字)，为后续批量任务重构提供回归护栏。</p>
 */
public class ArenaContractApiDecodeTest {

    /** 反射拿 private static decodePlayerSummary(String)。 */
    private static ArenaContractApi.PlayerSummary decode(String hex) throws Exception {
        Method m = ArenaContractApi.class.getDeclaredMethod("decodePlayerSummary", String.class);
        m.setAccessible(true);
        try {
            return (ArenaContractApi.PlayerSummary) m.invoke(null, hex);
        } catch (InvocationTargetException e) {
            // 把真实 cause 透出来，便于断言异常类型
            if (e.getCause() instanceof RuntimeException) throw (RuntimeException) e.getCause();
            throw e;
        }
    }

    /** 造 16 字（1024 hex）的返回数据：words[i] 为第 i 个 uint，null 视为 0。 */
    private static String hex16(BigInteger... words) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 16; i++) {
            BigInteger v = (i < words.length && words[i] != null) ? words[i] : BigInteger.ZERO;
            sb.append(String.format("%064x", v));
        }
        return sb.toString();
    }

    @Test
    public void 全零返回应解出零值与非置位布尔() throws Exception {
        ArenaContractApi.PlayerSummary s = decode(hex16());
        assertEquals(BigInteger.ZERO, s.walletBalance);
        assertEquals(BigInteger.ZERO, s.entriesToday);
        assertEquals(BigInteger.ZERO, s.entriesRemainingToday);
        assertFalse(s.jiaziTruncated);
        assertFalse(s.nextEntryFromPrize);
        assertFalse(s.seatedInCurrentRound);
    }

    @Test
    public void 关键字段应按既定偏移各归其位() throws Exception {
        // 11=entriesToday, 12=entriesRemainingToday, 15=seatedInCurrentRound(bool)
        String hex = hex16(
                null, null, null, null, null, null, null, null, null, null, null,
                BigInteger.valueOf(7),   // 11 entriesToday
                BigInteger.valueOf(5),   // 12 entriesRemainingToday
                null, null,
                BigInteger.ONE           // 15 seatedInCurrentRound -> true
        );
        ArenaContractApi.PlayerSummary s = decode(hex);
        assertEquals("第 11 字应解为 entriesToday", 0, s.entriesToday.compareTo(BigInteger.valueOf(7)));
        assertEquals("第 12 字应解为 entriesRemainingToday", 0, s.entriesRemainingToday.compareTo(BigInteger.valueOf(5)));
        assertTrue("第 15 字非零应解为 seated=true", s.seatedInCurrentRound);
    }

    @Test
    public void 剩余场次为巨大uint256时应精确解出() throws Exception {
        BigInteger huge = new BigInteger("ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff", 16);
        BigInteger[] words = new BigInteger[16];
        words[12] = huge;
        ArenaContractApi.PlayerSummary s = decode(hex16(words));
        assertEquals("接近 2^256 的 uint 不应溢出或截断", huge, s.entriesRemainingToday);
    }

    @Test
    public void bool字段全零字应解为false非零应解为true() throws Exception {
        // 10=jiaziTruncated, 14=nextEntryFromPrize
        BigInteger[] w = new BigInteger[16];
        w[10] = BigInteger.ZERO;
        w[14] = BigInteger.valueOf(2);
        ArenaContractApi.PlayerSummary s = decode(hex16(w));
        assertFalse(s.jiaziTruncated);
        assertTrue(s.nextEntryFromPrize);
    }

    @Test
    public void 输入带0x前缀也应正确清洗后解码() throws Exception {
        String hex = "0x" + hex16(BigInteger.valueOf(9) /*0 walletBalance*/);
        ArenaContractApi.PlayerSummary s = decode(hex);
        assertEquals(0, s.walletBalance.compareTo(BigInteger.valueOf(9)));
    }

    @Test
    public void 返回长度不足一千零二十四应抛异常而非静默返回零() {
        String tooShort = hex16(BigInteger.ONE).substring(0, 500);
        try {
            decode(tooShort);
            fail("长度不足必须抛异常：静默返回 0 会让异常 RPC 数据被误读成『新号没资产』");
        } catch (RuntimeException expected) {
            assertTrue(expected.getMessage() != null && expected.getMessage().contains("1024"));
        } catch (Exception e) {
            fail("应抛 RuntimeException，实际: " + e);
        }
    }
}
