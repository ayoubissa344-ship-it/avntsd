package com.avntsd.analysis;

import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import java.util.*;

/** Intraprocedural reaching-definitions, use-def, and constant-propagation analyses. */
public final class DataFlow {
    private DataFlow() {}
    public record Definition(String id, String variable, String expression, int line, boolean parameter) {}
    public record Facts(Set<String> reachingIn, Set<String> reachingOut,
                       Map<String, String> constantsIn, Map<String, String> constantsOut,
                       Map<String, Set<String>> useDef) {}
    public record Result(String function, List<Definition> definitions, Map<String, Facts> blocks,
                        int iterations, boolean converged) {}
    private enum K { UNDEF, CONST, OVER }
    private record C(K k, long v) {
        static C u(){return new C(K.UNDEF,0);} static C c(long v){return new C(K.CONST,v);} static C o(){return new C(K.OVER,0);}
        C join(C x){if(k==K.UNDEF)return x;if(x.k==K.UNDEF)return this;return k==K.CONST&&x.k==K.CONST&&v==x.v?this:o();}
        String show(){return k==K.CONST?Long.toString(v):k.name();}
    }
    public static Result analyze(Ir.Function f) {
        List<Definition> ds=new ArrayList<>(); Map<String,Set<String>> defsByVar=new TreeMap<>();
        Map<String,Set<String>> gen=new HashMap<>(),kill=new HashMap<>(); Map<String,Map<String,String>> stmtDefs=new HashMap<>();
        Set<String> paramIds=new TreeSet<>();
        for(String p:f.params()){String id=f.name()+":PARAM:"+p;ds.add(new Definition(id,p,"<parameter>",f.loc().line(),true));defsByVar.computeIfAbsent(p,k->new TreeSet<>()).add(id);paramIds.add(id);}
        for(Ir.Block b:f.blocks().values()){
            Set<String> g=new TreeSet<>(),k=new TreeSet<>();Map<String,String> sd=new HashMap<>();int n=0;
            for(Ir.Stmt st:b.stmts()){
                String v=null,e="";if(st instanceof Ir.Assign a){v=a.var();e=Expr.show(a.expr());}else if(st instanceof Ir.Call c&&c.var()!=null){v=c.var();e="<call "+c.callee()+">";}else if(st instanceof Ir.Load l){v=l.target();e="<load *"+l.pointer()+">";}
                if(v!=null){String id=f.name()+":"+b.id()+":"+n;ds.add(new Definition(id,v,e,st.loc().line(),false));Set<String> known=defsByVar.computeIfAbsent(v,z->new TreeSet<>());k.addAll(known);for(Iterator<String> gi=g.iterator();gi.hasNext();)if(variable(ds,gi.next()).equals(v))gi.remove();g.add(id);known.add(id);sd.put(id,v);}
                else if(st instanceof Ir.Unsupported || st instanceof Ir.Store){for(Definition d:ds)k.add(d.id());g.clear();}
                n++;
            }gen.put(b.id(),g);kill.put(b.id(),k);stmtDefs.put(b.id(),sd);
        }
        // Complete KILL sets only after all definitions are known (including later blocks).
        Set<String> allDefinitionIds=new TreeSet<>();for(Definition d:ds)allDefinitionIds.add(d.id());
        for(Ir.Block b:f.blocks().values()){
            Set<String> k=new TreeSet<>();boolean unknownWrite=false;
            for(Ir.Stmt st:b.stmts()){
                String v=st instanceof Ir.Assign a?a.var():st instanceof Ir.Call c?c.var():st instanceof Ir.Load l?l.target():null;
                if(v!=null)k.addAll(defsByVar.getOrDefault(v,Set.of()));
                else if(st instanceof Ir.Unsupported || st instanceof Ir.Store)unknownWrite=true;
            }
            if(unknownWrite)k.addAll(allDefinitionIds);kill.put(b.id(),k);
        }
        Map<String,Set<String>> in=new HashMap<>(),out=new HashMap<>();for(String b:f.blocks().keySet()){in.put(b,new TreeSet<>());out.put(b,new TreeSet<>());}
        Deque<String> q=new ArrayDeque<>();Set<String> queued=new HashSet<>();q.add(f.entry());queued.add(f.entry());int it=0;boolean conv=true;
        while(!q.isEmpty()){if(++it>100000){conv=false;break;}String b=q.remove();queued.remove(b);Set<String> ni=new TreeSet<>();if(b.equals(f.entry()))ni.addAll(paramIds);for(String p:preds(f,b))ni.addAll(out.get(p));Set<String> no=new TreeSet<>(ni);no.removeAll(kill.get(b));no.addAll(gen.get(b));if(!ni.equals(in.get(b))||!no.equals(out.get(b))){in.put(b,ni);out.put(b,no);for(String s:f.successors(b))if(queued.add(s))q.add(s);}}
        Map<String,Map<String,C>> ci=new HashMap<>(),co=new HashMap<>();for(String b:f.blocks().keySet()){ci.put(b,empty(f.variables()));co.put(b,empty(f.variables()));}
        Map<String,C> ps=empty(f.variables());ps.replaceAll((v,x)->C.o());for(String p:f.params())ps.put(p,C.o());ci.put(f.entry(),ps);q.clear();queued.clear();q.add(f.entry());queued.add(f.entry());int ciIt=0;
        while(!q.isEmpty()){if(++ciIt>100000){conv=false;break;}String b=q.remove();queued.remove(b);Map<String,C> ni=empty(f.variables());if(b.equals(f.entry()))merge(ni,ps);for(String p:preds(f,b))merge(ni,co.get(p));Map<String,C> no=new TreeMap<>(ni);for(Ir.Stmt st:f.blocks().get(b).stmts()){if(st instanceof Ir.Assign a)no.put(a.var(),eval(a.expr(),no));else if(st instanceof Ir.Call c&&c.var()!=null)no.put(c.var(),C.o());else if(st instanceof Ir.Load l)no.put(l.target(),C.o());else if(st instanceof Ir.Unsupported || st instanceof Ir.Store)no.replaceAll((v,x)->C.o());}if(!ni.equals(ci.get(b))||!no.equals(co.get(b))){ci.put(b,ni);co.put(b,no);for(String s:f.successors(b))if(queued.add(s))q.add(s);}}
        Map<String,Facts> facts=new LinkedHashMap<>();
        for(Ir.Block b:f.blocks().values()){Set<String> reaching=new TreeSet<>(in.get(b.id()));Map<String,Set<String>> ud=new TreeMap<>();int n=0;for(Ir.Stmt st:b.stmts()){List<Expr> used=new ArrayList<>();if(st instanceof Ir.Assign a)used.add(a.expr());else if(st instanceof Ir.Call c)used.addAll(c.args());else if(st instanceof Ir.Store stx)used.add(stx.value());for(Expr e:used)for(String v:Expr.vars(e)){Set<String> hit=new TreeSet<>();for(String d:reaching)if(variable(ds,d).equals(v))hit.add(d);ud.put(b.id()+":"+n+":"+v,hit);}String v=st instanceof Ir.Assign a?a.var():st instanceof Ir.Call c?c.var():st instanceof Ir.Load l?l.target():null;if(v!=null){reaching.removeIf(d->variable(ds,d).equals(v));String id=f.name()+":"+b.id()+":"+n;if(stmtDefs.getOrDefault(b.id(),Map.of()).containsKey(id))reaching.add(id);}else if(st instanceof Ir.Unsupported || st instanceof Ir.Store)reaching.clear();n++;}
            // Terminators use values too: include branch predicates and return expressions
            // in use-def chains, after the block's final statement transfer.
            Expr termUse = null;
            String termKind = "";
            if (b.term() instanceof Ir.Branch branch) { termUse = branch.cond(); termKind = "branch"; }
            else if (b.term() instanceof Ir.Return ret && ret.value() != null) { termUse = ret.value(); termKind = "return"; }
            if (termUse != null) for (String v : Expr.vars(termUse)) {
                Set<String> hit = new TreeSet<>();
                for (String d : reaching) if (variable(ds, d).equals(v)) hit.add(d);
                ud.put(b.id()+":TERM:"+termKind+":"+v, hit);
            }
            facts.put(b.id(),new Facts(copy(in.get(b.id())),copy(out.get(b.id())),show(ci.get(b.id())),show(co.get(b.id())),ud));}
        return new Result(f.name(),List.copyOf(ds),facts,it+ciIt,conv);
    }
    private static String variable(List<Definition>d,String id){for(Definition x:d)if(x.id().equals(id))return x.variable();return "";}
    private static Set<String> copy(Set<String>s){return Collections.unmodifiableSet(new TreeSet<>(s));}
    private static List<String> preds(Ir.Function f,String b){List<String>r=new ArrayList<>();for(String p:f.blocks().keySet())if(f.successors(p).contains(b))r.add(p);return r;}
    private static Map<String,C> empty(Set<String>vs){Map<String,C>m=new TreeMap<>();for(String v:vs)m.put(v,C.u());return m;}
    private static void merge(Map<String,C>a,Map<String,C>b){for(String k:a.keySet())a.put(k,a.get(k).join(b.getOrDefault(k,C.u())));}
    private static Map<String,String> show(Map<String,C>m){Map<String,String>r=new TreeMap<>();m.forEach((k,v)->r.put(k,v.show()));return r;}
    private static C eval(Expr e,Map<String,C>s){
        if(e instanceof Expr.Num n)return C.c(n.v());if(e instanceof Expr.Cast c)return eval(c.value(),s);if(e instanceof Expr.Var v)return s.getOrDefault(v.name(),C.o());
        if(e instanceof Expr.Un u){C x=eval(u.e(),s);if(x.k!=K.CONST)return x.k==K.UNDEF?x:C.o();return u.op().equals("-")?C.c(x.v==Long.MIN_VALUE?Long.MIN_VALUE:-x.v):u.op().equals("!")?C.c(x.v==0?1:0):C.o();}
        Expr.Bin b=(Expr.Bin)e;C a=eval(b.l(),s),x=eval(b.r(),s);if(a.k==K.UNDEF||x.k==K.UNDEF)return C.u();if(a.k!=K.CONST||x.k!=K.CONST)return C.o();try{return switch(b.op()){case "+"->C.c(Math.addExact(a.v,x.v));case "-"->C.c(Math.subtractExact(a.v,x.v));case "*"->C.c(Math.multiplyExact(a.v,x.v));case "<"->C.c(a.v<x.v?1:0);case "<="->C.c(a.v<=x.v?1:0);case ">"->C.c(a.v>x.v?1:0);case ">="->C.c(a.v>=x.v?1:0);case "=="->C.c(a.v==x.v?1:0);case "!="->C.c(a.v!=x.v?1:0);case "&&"->C.c(a.v!=0&&x.v!=0?1:0);case "||"->C.c(a.v!=0||x.v!=0?1:0);default->C.o();};}catch(ArithmeticException ex){return C.o();}}
}
