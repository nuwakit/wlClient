package com.lgns.util;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 全局线程调度入口（阶段1：可维护性收敛）。
 *
 * <p>项目此前散落 129 处 {@code new Thread(...).start()} 与 183 处 {@code runOnUiThread}，
 * 线程无名字、无复用、无统一取消点，排查卡顿/泄漏时难以定位。本类提供三个语义清晰的通道：</p>
 * <ul>
 *   <li>{@link #networkIO()} —— 一次性后台任务（链上 RPC、余额查询等）。用缓存线程池，
 *   行为与原来「每任务一条新线程」等价（各自并发），仅多了线程复用与名字，替换零风险。</li>
 *   <li>{@link #diskIO()} —— SharedPreferences / SQLite 读写。单线程串行，天然规避
 *   SQLite 多线程写冲突，比原来各起线程并发写更安全。</li>
 *   <li>{@link #main()} / {@link #post(Runnable)} —— 回主线程刷新 UI。</li>
 * </ul>
 *
 * <p>注意：批量任务内部的 nonce 顺序、封盘轮询、取消标记（{@code isCancelRequested}/
 * {@code stopAfterRound}）都在任务自身线程里顺序执行，交给 {@link #networkIO()} 后语义不变；
 * 切勿把「同一批号需串行发送」的逻辑拆到多个 execute 里并发跑。</p>
 */
public final class AppExecutors {

    private static final AppExecutors INSTANCE = new AppExecutors();

    private final ExecutorService diskIO;
    private final ExecutorService networkIO;
    private final Handler mainHandler;

    private AppExecutors() {
        diskIO = Executors.newSingleThreadExecutor(namedFactory("app-disk-io"));
        networkIO = Executors.newCachedThreadPool(namedFactory("app-net-io"));
        mainHandler = new Handler(Looper.getMainLooper());
    }

    /** 全局单例。 */
    public static AppExecutors get() {
        return INSTANCE;
    }

    /** 一次性后台/网络任务通道，等价于原来的 {@code new Thread(r).start()}。 */
    public Executor networkIO() {
        return networkIO;
    }

    /** 串行磁盘/DB 通道。 */
    public Executor diskIO() {
        return diskIO;
    }

    /** 主线程通道，可直接当 {@link Executor} 用（等价 {@code runOnUiThread}）。 */
    public Executor main() {
        return command -> mainHandler.post(command);
    }

    /** post 到主线程。 */
    public void post(Runnable r) {
        mainHandler.post(r);
    }

    /** 延迟 post 到主线程。 */
    public void postDelayed(Runnable r, long delayMillis) {
        mainHandler.postDelayed(r, delayMillis);
    }

    /** 移除尚未执行的主线程回调。 */
    public void removeCallbacks(Runnable r) {
        mainHandler.removeCallbacks(r);
    }

    /**
     * 需要 Future / 关闭语义时拿原始线程池（一般业务用 {@link #networkIO()} 即可）。
     */
    public ExecutorService networkIOService() {
        return networkIO;
    }

    /** 给线程起可读名字，便于 logcat / Profiler 定位来源。 */
    private static ThreadFactory namedFactory(final String prefix) {
        final AtomicInteger seq = new AtomicInteger(0);
        return r -> {
            Thread t = new Thread(r, prefix + "-" + seq.incrementAndGet());
            t.setDaemon(false);
            return t;
        };
    }
}
