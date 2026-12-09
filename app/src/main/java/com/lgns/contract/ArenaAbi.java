package com.lgns.contract;

import org.web3j.utils.Numeric;

import java.math.BigInteger;

/**
 * Arena 合约 ABI 的「纯 hex 编解码」原语（阶段5：从 {@link ArenaContractApi} 抽出的第一块解码层）。
 *
 * <p>这几个方法只做「32 字节字（64 hex）↔ BigInteger / boolean」的位运算，不碰选择器、不发
 * {@code eth_call}、不依赖任何数据模型，是整条链上访问层里最底层、可独立单测的一块，故最先下沉。</p>
 *
 * <p>取舍同 {@link ArenaContractApi}：一律不走 web3j {@code TypeDecoder}——其内部
 * {@code new BigInteger(byte[],int,int)} 三参构造器是 Java 9 API，低版本 Android 的
 * core-oj.jar 缺失会 {@code NoSuchMethodError} 崩溃，所以按字手工切片。</p>
 *
 * <p>{@link ArenaContractApi} 保留同名静态方法并逐字委托到这里，137 处既有调用点无需改动；
 * 新增的解码逻辑请优先落在本类。</p>
 */
public final class ArenaAbi {

    private ArenaAbi() { }

    /** 一个 32 字节布尔字全 0 的 hex，用于 {@link #safeHexBool} 判定 false */
    private static final String ZERO_WORD =
            "0000000000000000000000000000000000000000000000000000000000000000";

    /**
     * 手动解析返回值中第 wordIndex 个 uint256 字（32 字节 = 64 hex）。
     * 不走 web3j TypeDecoder：其内部 new BigInteger(byte[],int,int) 三参构造器
     * 是 Java 9 API，低版本 Android 的 core-oj.jar 缺失 → NoSuchMethodError 崩溃。
     */
    public static BigInteger decodeUint256At(String hexWith0x, int wordIndex) {
        if (hexWith0x == null) return BigInteger.ZERO;
        String hex = Numeric.cleanHexPrefix(hexWith0x);
        int from = wordIndex * 64;
        if (hex.length() < from + 64) return BigInteger.ZERO;
        try {
            return new BigInteger(hex.substring(from, from + 64), 16);
        } catch (NumberFormatException e) {
            return BigInteger.ZERO;
        }
    }

    /** uint256 → 64 位 hex 字（不含 0x），手拼 calldata 统一用它，防多处重复写补零逻辑。 */
    public static String wordHex(BigInteger v) {
        return Numeric.toHexStringNoPrefixZeroPadded(v, 64);
    }

    /**
     * 取第 {@code fieldIndex} 个 32 字节字当 uint256；越界或格式异常一律回 0。
     *
     * <p>非抛异常的取舍：展示层宁可显示 0（配合日志里的 hex 可回溯），
     * 也不要因为一个字段把整行数据弄丢。</p>
     */
    public static BigInteger safeHexUint(String hex, int fieldIndex) {
        try {
            int offset = fieldIndex * 64;
            if (offset + 64 > hex.length()) return BigInteger.ZERO;
            return new BigInteger(hex.substring(offset, offset + 64), 16);
        } catch (Exception e) {
            return BigInteger.ZERO;
        }
    }

    /** 取第 {@code fieldIndex} 个字当 bool：非全 0 即 true，越界或异常回 false。 */
    public static boolean safeHexBool(String hex, int fieldIndex) {
        try {
            int offset = fieldIndex * 64;
            if (offset + 64 > hex.length()) return false;
            String word = hex.substring(offset, offset + 64);
            return !ZERO_WORD.equals(word);
        } catch (Exception e) {
            return false;
        }
    }
}
