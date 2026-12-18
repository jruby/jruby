package org.jruby.ir.targets.indy;

import org.jruby.runtime.builtin.IRubyObject;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;

import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;
import java.lang.invoke.VarHandle;

import static org.jruby.util.CodegenUtils.p;
import static org.jruby.util.CodegenUtils.sig;

/**
 * A literal site for one use of a literal operand that has several uses in a compilation unit.
 *
 * All uses share a static field in the compiled class. Each use's site wraps the literal's own site. The first site to
 * run builds the object with it and stores the object in the field with a compare-and-set, so a racing site gets the
 * stored object, not its own. Every site then binds itself to the stored object as a constant.
 */
public class SharedLiteralSite extends MutableCallSite {
    private static final MethodHandle INIT = findInit();

    private final VarHandle field;
    private final MethodHandle construct;

    private SharedLiteralSite(MethodType type, VarHandle field, MethodHandle construct) {
        super(type);

        this.field = field;
        this.construct = construct;

        setTarget(INIT.bindTo(this).asCollector(Object[].class, type.parameterCount()).asType(type));
    }

    public static final Handle BOOTSTRAP = new Handle(
            Opcodes.H_INVOKESTATIC,
            p(SharedLiteralSite.class),
            "bootstrap",
            sig(CallSite.class, MethodHandles.Lookup.class, String.class, MethodType.class, String.class, MethodHandle.class, Object[].class),
            false);

    /**
     * @param fieldName the static field, of type IRubyObject, in the caller's class that holds the shared object
     * @param literalBootstrap the bootstrap the literal's site would use when not shared
     * @param literalArgs that bootstrap's static arguments
     */
    public static CallSite bootstrap(MethodHandles.Lookup lookup, String name, MethodType type, String fieldName, MethodHandle literalBootstrap, Object... literalArgs) throws Throwable {
        Object[] args = new Object[literalArgs.length + 3];
        args[0] = lookup;
        args[1] = name;
        args[2] = type;
        System.arraycopy(literalArgs, 0, args, 3, literalArgs.length);

        CallSite literalSite = (CallSite) literalBootstrap.invokeWithArguments(args);
        VarHandle field = lookup.findStaticVarHandle(lookup.lookupClass(), fieldName, IRubyObject.class);

        return new SharedLiteralSite(type, field, literalSite.dynamicInvoker());
    }

    private Object init(Object[] args) throws Throwable {
        IRubyObject value = (IRubyObject) field.getAcquire();

        if (value == null) {
            IRubyObject built = (IRubyObject) construct.invokeWithArguments(args);
            IRubyObject witness = (IRubyObject) field.compareAndExchange((IRubyObject) null, built);
            value = witness == null ? built : witness;
        }

        MethodType type = type();
        setTarget(MethodHandles.dropArguments(MethodHandles.constant(type.returnType(), value), 0, type.parameterList()));

        return value;
    }

    private static MethodHandle findInit() {
        try {
            return MethodHandles.lookup().findVirtual(SharedLiteralSite.class, "init", MethodType.methodType(Object.class, Object[].class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }
}
