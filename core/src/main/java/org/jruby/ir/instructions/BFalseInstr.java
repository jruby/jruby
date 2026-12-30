package org.jruby.ir.instructions;

import org.jruby.ir.IRManager;
import org.jruby.ir.IRVisitor;
import org.jruby.ir.Operation;
import org.jruby.ir.operands.Boolean;
import org.jruby.ir.operands.Label;
import org.jruby.ir.operands.Operand;
import org.jruby.ir.persistence.IRReaderDecoder;
import org.jruby.ir.runtime.IRRuntimeHelpers;
import org.jruby.ir.transformations.inlining.CloneInfo;
import org.jruby.parser.StaticScope;
import org.jruby.runtime.DynamicScope;
import org.jruby.runtime.ThreadContext;
import org.jruby.runtime.builtin.IRubyObject;

public class BFalseInstr extends OneOperandBranchInstr implements FixedArityInstr {
    public BFalseInstr(Label jmpTarget, Operand v) {
        super(Operation.B_FALSE, jmpTarget, v);
    }

    @Override
    public Instr clone(CloneInfo ii) {
        return new BFalseInstr(ii.getRenamedLabel(getJumpTarget()), getArg1().cloneForInlining(ii));
    }

    public static BFalseInstr decode(IRReaderDecoder d) {
        return new BFalseInstr(d.decodeLabel(), d.decodeOperand());
    }

    @Override
    public Instr simplifyInstr(IRManager manager) {
        if (getArg1() instanceof Boolean && ((Boolean) getArg1()).isFalse()) return new JumpInstr(getJumpTarget());
        if (getArg1().isTruthyImmediate()) return NopInstr.NOP;

        return super.simplifyInstr(manager);
    }

    @Override
    public void visit(IRVisitor visitor) {
        visitor.BFalseInstr(this);
    }

    @Override
    public int interpretAndGetNewIPC(ThreadContext context, DynamicScope currDynScope, StaticScope currScope, IRubyObject self, Object[] temp, int ipc) {
        Object value1 = getArg1().retrieve(context, self, currScope, currDynScope, temp);
        return !IRRuntimeHelpers.isTrue((IRubyObject) value1) ? getJumpTarget().getTargetPC() : ipc;
    }
}
