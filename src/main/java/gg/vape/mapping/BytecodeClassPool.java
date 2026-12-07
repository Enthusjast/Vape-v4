package gg.vape.mapping;

import gg.vape.mapping.MappingClassBytecodeResolver;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URL;
import javassist.ByteArrayClassPath;
import javassist.ClassPath;
import javassist.ClassPool;
import javassist.CtClass;
import javassist.NotFoundException;
import javassist.bytecode.Descriptor;

public class BytecodeClassPool
extends ClassPool {
    private final MappingClassBytecodeResolver W;

    private static Exception a(Exception exception) {
        return exception;
    }

    @Override
    public CtClass get(String string) throws NotFoundException {
        CtClass ctClass = this.validCachedClass(string);
        if (ctClass != null) {
            return ctClass;
        }
        CtClass rebuilt = this.buildGameClassFromBytes(string);
        if (rebuilt != null) {
            return rebuilt;
        }
        try {
            return super.get(string);
        }
        catch (NotFoundException notFoundException) {
            if (this.N(string)) {
                return super.get(string);
            }
            throw notFoundException;
        }
    }

    private CtClass validCachedClass(String string) {
        if (!isGameClass(string)) {
            return null;
        }
        try {
            CtClass ctClass = super.getOrNull(string);
            if (ctClass == null) {
                return null;
            }
            ctClass.getClassFile2();
            return ctClass;
        }
        catch (Throwable throwable) {
            return null;
        }
    }

    private CtClass buildGameClassFromBytes(String string) {
        if (!isGameClass(string)) {
            return null;
        }
        byte[] byArray = LunarBakedClassCache.lookup(string);
        if (!LunarBakedClassCache.nameMatches(byArray, string)) {
            byArray = this.W.y(string);
            if (!LunarBakedClassCache.nameMatches(byArray, string)) {
                return null;
            }
        }
        try {
            return super.makeClass(new ByteArrayInputStream(byArray));
        }
        catch (Throwable throwable) {
            return null;
        }
    }

    public BytecodeClassPool(MappingClassBytecodeResolver mappingClassBytecodeResolver) {
        super(true);
        this.W = mappingClassBytecodeResolver;
        this.insertClassPath(new GameClassPath());
    }

    private static boolean isGameClass(String string) {
        return string != null
            && (string.startsWith("net.minecraft.") || string.startsWith("net.minecraftforge."));
    }

    private static final class GameClassPath implements ClassPath {
        @Override
        public InputStream openClassfile(String classname) {
            if (!isGameClass(classname)) {
                return null;
            }
            byte[] byArray = LunarBakedClassCache.lookup(classname);
            if (!LunarBakedClassCache.nameMatches(byArray, classname)) {
                return null;
            }
            return new ByteArrayInputStream(byArray);
        }

        @Override
        public URL find(String classname) {
            return null;
        }
    }

    @Override
    public CtClass getOrNull(String string) {
        CtClass ctClass = this.validCachedClass(string);
        if (ctClass != null) {
            return ctClass;
        }
        CtClass rebuilt = this.buildGameClassFromBytes(string);
        if (rebuilt != null) {
            return rebuilt;
        }
        return super.getOrNull(string);
    }

    private boolean N(String string) {
        String className = string;
        if (className.startsWith("[")) {
            className = Descriptor.toClassName(className);
        }
        while (className.endsWith("[]")) {
            className = className.substring(0, className.length() - 2);
        }
        byte[] byArray = this.W.y(className);
        if (byArray != null) {
            this.insertClassPath(new ByteArrayClassPath(className, byArray));
            return true;
        }
        return false;
    }
}
