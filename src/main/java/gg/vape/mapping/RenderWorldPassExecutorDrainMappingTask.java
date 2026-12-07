package gg.vape.mapping;

import gg.vape.Vape;
import gg.vape.event.impl.EventRenderWorldPassExecutorDrain;
import gg.vape.mapping.JavassistMappingTask;
import gg.vape.mapping.MappedClasses;
import javassist.ClassPool;
import javassist.CtClass;

public class RenderWorldPassExecutorDrainMappingTask
extends JavassistMappingTask {
    private static final String c;

    void V() {
        // 注入到 GameRenderer.update/render 入口。26.2 fabric 该入口 GL 上下文
        // 可能尚未绑定，EventRenderWorldPassExecutorDrain 内部做 GL 就绪检测并
        // 延迟任务，避免 FATAL ERROR 与死锁。
        this.c(Vape.INSTANCE.getMappings().RY.J, EventRenderWorldPassExecutorDrain.class, c);
    }

    public RenderWorldPassExecutorDrainMappingTask() {
        super(MappedClasses.FW);
    }

    @Override
    public void transform() {
        this.V();
    }

    private static String r() {
        // 部分第三方加载器（如 Lunar 的 Genesis/Knot）在响应
        // net/minecraft/class_9779.class 时返回内部名仍是混淆名（gez）的字节，
        // Javassist 在 type-check new Event($1) 时会报
        // "cannot find net.minecraft.class_9779: gez found in ..."，
        // 整个渲染钩子安装失败，framesInitialized 永远为 false，初始化卡在阶段 23。
        // 该事件的 partialTicks 目前没有监听者使用，这里直接改用无参构造器
        // new EventRenderWorldPassExecutorDrain()，彻底避开对游戏类型的解析。
        return "";
    }

    static {
        String args;
        try {
            args = RenderWorldPassExecutorDrainMappingTask.r();
        }
        catch (Throwable throwable) {
            args = "0.0f";
        }
        c = args;
    }
}
