package com.avntsd.unit.analysis;

import com.avntsd.analysis.DataFlow;
import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DataFlowTest {
    @Test void reachingDefinitionsAndConstantsPropagate() {
        Ir.Loc loc=new Ir.Loc(7,1);
        Ir.Block b=new Ir.Block("b0",List.of(
            new Ir.Assign("x",new Expr.Num(2),loc),
            new Ir.Assign("y",new Expr.Bin("+",new Expr.Var("x"),new Expr.Num(3)),loc)),
            new Ir.Return(new Expr.Var("y"),loc));
        Ir.Function f=new Ir.Function("calc",List.of(),"b0",Map.of("b0",b),loc);
        DataFlow.Result r=DataFlow.analyze(f);
        assertTrue(r.converged());
        assertEquals("5",r.blocks().get("b0").constantsOut().get("y"));
        assertTrue(r.blocks().get("b0").reachingOut().stream().anyMatch(x->x.contains(":b0:0")));
        assertTrue(r.blocks().get("b0").useDef().values().stream().anyMatch(s->s.stream().anyMatch(x->x.contains(":b0:0"))));
    }

    @Test void branchMergeDropsConflictingConstants() {
        Ir.Loc l=new Ir.Loc(1,1);
        Ir.Block entry=new Ir.Block("e",List.of(),new Ir.Branch(new Expr.Var("c"),"t","f",l));
        Ir.Block t=new Ir.Block("t",List.of(new Ir.Assign("x",new Expr.Num(1),l)),new Ir.Goto("j",l));
        Ir.Block f=new Ir.Block("f",List.of(new Ir.Assign("x",new Expr.Num(2),l)),new Ir.Goto("j",l));
        Ir.Block j=new Ir.Block("j",List.of(),new Ir.Return(new Expr.Var("x"),l));
        Ir.Function fn=new Ir.Function("choose",List.of("c"),"e",Map.of("e",entry,"t",t,"f",f,"j",j),l);
        DataFlow.Result r=DataFlow.analyze(fn);
        assertEquals("OVER",r.blocks().get("j").constantsIn().get("x"));
        assertTrue(r.blocks().get("j").reachingIn().stream().anyMatch(x->x.contains(":t:0")));
        assertTrue(r.blocks().get("j").reachingIn().stream().anyMatch(x->x.contains(":f:0")));
        assertTrue(r.blocks().get("e").useDef().get("e:TERM:branch:c").stream()
                .anyMatch(x -> x.contains(":PARAM:c")));
        Set<String> returnDefs = r.blocks().get("j").useDef().get("j:TERM:return:x");
        assertNotNull(returnDefs);
        assertTrue(returnDefs.stream().anyMatch(x -> x.contains(":t:0")));
        assertTrue(returnDefs.stream().anyMatch(x -> x.contains(":f:0")));
    }
}
