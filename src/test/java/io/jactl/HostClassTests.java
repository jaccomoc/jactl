/*
 * Copyright © 2022-2026 James Crawford
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package io.jactl;

import io.jactl.runtime.RuntimeError;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

public class HostClassTests extends BaseTest {
  
  public interface NewInterface {
    String process(String x);
    void processMap(Map x);
  }
  
  public static class NewBaseType {
    static boolean throwException = false;
    public NewBaseType() {}
    public NewBaseType(int i) {}
    public NewBaseType(String throwException) { throw new RuntimeException("throwing test exception"); }
    public String baseMethod2(NewBaseType x) { if (throwException) throw new RuntimeException("throwing test exception"); return "baseMethod";}
    public String baseMethod2(String x) { if (throwException) throw new RuntimeException("throwing test exception"); return "baseMethod: " + x;}
    public String baseMethod(String x) { if (throwException) throw new RuntimeException("throwing test exception"); return "baseMethod: " + x;}
    public static String baseStaticMethod() { if (throwException) throw new RuntimeException("throwing test exception"); return "baseStaticMethod";}
    public static String staticMethod() {  if (throwException) throw new RuntimeException("throwing test exception"); return "static in base"; }
  }

  public static class NewType extends NewBaseType implements NewInterface {
    static boolean throwException = false;
    String prefix;
    public NewType(String prefix) {this.prefix = prefix;}
    public NewType(String prefix, int i) { throw new RuntimeException("throwing test exception"); }
    public String process(String x) { if (throwException) throw new RuntimeException("throwing test exception"); return prefix + ": " + x; }
    public void processMap(Map x) { if (throwException) throw new RuntimeException("throwing test exception"); x.put("x", "xxx"); }
    public static void staticProcessMap(Map x) { if (throwException) throw new RuntimeException("throwing test exception"); x.put("x", "xxx"); }
    public String process2(String x) { if (throwException) throw new RuntimeException("throwing test exception"); return prefix + ": " + x; }
    public String process2(int x, int y) { if (throwException) throw new RuntimeException("throwing test exception"); return prefix + ": " + x + ": " + y; }
    public static String staticMethod() { if (throwException) throw new RuntimeException("throwing test exception"); return "static"; }
    public static String staticMethod2(String x) { if (throwException) throw new RuntimeException("throwing test exception"); return "static: " + x; }
    public Object listMethod(List x) { return x; }
    public static Object staticListMethod(List x) { return x; }
    public Object listMethod2(List x, String s) { return x; }
    public static Object staticListMethod2(List x, String s) { return x; }
    public Object listMethod3(int i, int j, int k) { return Utils.listOf(i, j, k); }
  }

  @BeforeEach
  public void beforeEach() {
    NewType.throwException = false;
    NewBaseType.throwException = false;
  }
  
  @Test public void hostAccess() {
    // Checkpointing not currently supported due to risk of malicious injection attacks
    skipCheckpointTests = true;

    globals.put("bindingVar", new NewType("prefix"));
    testError("bindingVar.process('abc')", "access to host classes not allowed");
    allowHostAccess = true;
    allowHostClassLookup = n -> n.equals(NewType.class.getName());
    test("bindingVar.process('abc')", "prefix: abc");
    test("def m = [:]; bindingVar.processMap(m); m.x", "xxx");
    test("def m = [:]; bindingVar.staticProcessMap(m); m.x", "xxx");
    test("def m = [x:'abc']; bindingVar.processMap(m)", null);
    test("def m = [x:'abc']; bindingVar.processMap(m); m.x", "xxx");
    testError("bindingVar.process(x:'abc')", "does not support named arguments");
    testError("def x = bindingVar; x.process(x:'abc')", "does not support named arguments");
    testError("def f = bindingVar.process; f(x:'abc')", "does not support named arguments");
    test("bindingVar.process2('abc')", "prefix: abc");
    test("bindingVar.staticMethod()", "static");
    test("def x = bindingVar.process; x('abc')", "prefix: abc");
    test("bindingVar.'process'('abc')", "prefix: abc");
    test("def x = 'process'; bindingVar.\"$x\"('abc')", "prefix: abc");
    test("def x = 'process'; def y = bindingVar; y.\"$x\"('abc')", "prefix: abc");
    test("def x = 'process'; def y = bindingVar; def f = y.\"$x\"; f('abc')", "prefix: abc");
    test("def m = [:]; def f = bindingVar.staticProcessMap; f(m); m.x", "xxx");
    test("def m = [:]; def f = bindingVar.\"${'staticProcessMap'}\"; f(m); m.x", "xxx");

    classAccessToGlobals = true;
    test("class X { static def fff() { def x = 'process'; def y = bindingVar; def f = y.\"$x\"; f('abc') } }; X.fff()", "prefix: abc");
    test("class X { static def fff() { def x = 'process'; def y = bindingVar; def f = y.\"$x\"; f('abc') } }; def g = X.fff; g()", "prefix: abc");
    test("class X { def fff() { def x = 'process'; def y = bindingVar; def f = y.\"$x\"; f('abc') } }; new X().fff()", "prefix: abc");
    test("class X { def fff() { def x = 'process'; def y = bindingVar; def f = y.\"$x\"; f('abc') } }; def g = new X().fff; g()", "prefix: abc");
    
    NewType.throwException = true;
    NewBaseType.throwException = true;
    testError("bindingVar.process('abc')", "error invoking host class method");
    testError("def m = [:]; bindingVar.processMap(m); m.x", "error invoking host class method");
    testError("def m = [:]; bindingVar.staticProcessMap(m); m.x", "error invoking host class method");
  }

  @Test public void hostClassLookupFail() {
    skipCheckpointTests = true;
    testError("io.jactl.ComplilerTest.NewType.staticMethod()", "unknown variable 'io'");
  }

  @Test public void hostClassLookupNull() {
    JactlContext ctx = JactlContext.create().allowHostClassLookup(null).build();
    try {
      NewType x = new NewType("pre");
      HashMap globals = new HashMap();
      globals.put("x", x);
      JactlScript script = Jactl.compileScript("x.process('abc')", globals, ctx);
      script.eval(globals);
      fail("Expected error");
    }
    catch (RuntimeError e) {
      assertTrue(e.getMessage().toLowerCase().contains("not allowed"));
    }
  }
  
  @Test public void hostClassLookup() {
    skipCheckpointTests = true;
    allowHostAccess = true;
    allowHostClassLookup = n -> n.startsWith("io.jactl.HostClassTests");
    
    test("io.jactl.HostClassTests.NewType.staticMethod()", "static");
    testError("io.jactl.HostClassTests.NewType.process('abc')", "could not find static public method");
    test("class X { static def fff() { io.jactl.HostClassTests.NewType.staticMethod() } }; X.fff()", "static");
    test("class X { def fff() { io.jactl.HostClassTests.NewType.staticMethod() } }; new X().fff()", "static");
    test("new io.jactl.HostClassTests.NewType('pre').process('abc')", "pre: abc");
    test("new io.jactl.HostClassTests.NewType(sleep(1,'pre')).process('abc')", "pre: abc");
    test("io.jactl.HostClassTests.NewType x = new io.jactl.HostClassTests.NewType('pre'); x.process('abc')", "pre: abc");
    test("io.jactl.HostClassTests.NewType x = new io.jactl.HostClassTests.NewType('pre'); x.'process'('abc')", "pre: abc");
    testError("io.jactl.HostClassTests.NewType x; x.process('abc')", "cannot invoke method on null object");
    testError("io.jactl.HostClassTests.NewType x; x.'process'('abc')", "cannot invoke method on null object");
    testError("io.jactl.HostClassTests.NewType x; x.processMap([:])", "cannot invoke method on null object");
    testError("io.jactl.HostClassTests.NewType x; x.'processMap'([:])", "cannot invoke method on null object");
    test("io.jactl.HostClassTests.NewType x; x?.process('abc')", null);
    test("io.jactl.HostClassTests.NewType x; x?.processMap([:])", null);
    test("def x = new io.jactl.HostClassTests.NewType('pre'); x.process('abc')", "pre: abc");
    test("def x = new io.jactl.HostClassTests.NewType('pre'); def y = 'abc'; x.process(y)", "pre: abc");
    test("def x = new io.jactl.HostClassTests.NewType('pre'); def f = x.process; f('abc')", "pre: abc");
    test("io.jactl.HostClassTests.NewType x = new io.jactl.HostClassTests.NewType('pre'); x.staticMethod()", "static");
    test("def x = new io.jactl.HostClassTests.NewType[1]; x[0] = new io.jactl.HostClassTests.NewType('newprefix'); x[0].process('abc')", "newprefix: abc");
    test("def x = new io.jactl.HostClassTests.NewType[1]; x[0] = new io.jactl.HostClassTests.NewType('newprefix'); x[0].staticMethod()", "static");
    test("io.jactl.HostClassTests.NewType[] x = new io.jactl.HostClassTests.NewType[1]; x[0] = new io.jactl.HostClassTests.NewType('newprefix'); x[0].staticMethod()", "static");
    test("io.jactl.HostClassTests.NewType[] x = new io.jactl.HostClassTests.NewType[1]; x[0] = new io.jactl.HostClassTests.NewType('newprefix'); def y = x[0]; y.staticMethod()", "static");
    testError("class X extends io.jactl.HostClassTests.NewType { }", "cannot extend host classes");
    test("switch (new io.jactl.HostClassTests.NewType('pre')) { io.jactl.HostClassTests.NewType -> 'NewType' }", "NewType");
    testError("([:] as io.jactl.HostClassTests.NewType).process('abc')", "cannot convert");
    testError("def x = [:]; (x as io.jactl.HostClassTests.NewType).process('abc')", "map cannot be cast");
    test("def x = new io.jactl.HostClassTests.NewType('pre'); def f = x.process; f('abc')", "pre: abc");
    test("def f = new io.jactl.HostClassTests.NewType('pre').process; f('abc')", "pre: abc");
    test("io.jactl.HostClassTests.NewType.staticMethod()", "static");
    test("def f = io.jactl.HostClassTests.NewType.staticMethod; f()", "static");
    test("def f = io.jactl.HostClassTests.NewType.staticMethod2; f('abc')", "static: abc");
    testError("def x = new io.jactl.HostClassTests.NewType(); x.process('abc')", "could not find public constructor");
    testError("import io.jactl.HostClassTests.NewType; def x = new NewType(); x.process('abc')", "could not find public constructor");
    testError("io.jactl.HostClassTests.NewType x = new io.jactl.HostClassTests.NewType('abc'); x.process()", "could not find public method");
    testError("def x = new io.jactl.HostClassTests.NewType('abc'); x.process()", "could not find public method");
    testError("def x = new io.jactl.HostClassTests.NewType(); x.process('abc')", "could not find public constructor");
    test("io.jactl.HostClassTests.NewType f(io.jactl.HostClassTests.NewType t) { t }; f(new io.jactl.HostClassTests.NewType('pre')).process('abc')", "pre: abc");
    test("io.jactl.HostClassTests.NewType f(io.jactl.HostClassTests.NewType t) { def x = t; x }; f(new io.jactl.HostClassTests.NewType('pre')).process('abc')", "pre: abc");
    test("def f(io.jactl.HostClassTests.NewType t) { t }; f(new io.jactl.HostClassTests.NewType('pre')).process('abc')", "pre: abc");
    test("class X { io.jactl.HostClassTests.NewType f(io.jactl.HostClassTests.NewType t) { t } }; new X().f(new io.jactl.HostClassTests.NewType('pre')).process('abc')", "pre: abc");
    test("class X { io.jactl.HostClassTests.NewType f }; new X(new io.jactl.HostClassTests.NewType('pre')).f.process('abc')", "pre: abc");
    testError("class X { io.jactl.HostClassTests.NewType f }; new X(new io.jactl.HostClassTests.NewType('pre')).toJson()", "not available for host class");
    testError("class X { io.jactl.HostClassTests.NewType f }; new X(null).toJson()", "not available for host class");
    testError("class X { io.jactl.HostClassTests.NewType f }; X.fromJson('{\"f\":null}')", "not available for host class");
    testError("new io.jactl.HostClassTests.NewType('pre').toJson()", "not supported");
    testError("io.jactl.HostClassTests.NewType.fromJson('\"\"')", "could not find static public method");

    NewType.throwException = true;
    NewBaseType.throwException = true;
    testError("class X { static def fff() { io.jactl.HostClassTests.NewType.staticMethod() } }; X.fff()", "error invoking host class method");
    testError("class X { def fff() { io.jactl.HostClassTests.NewType.staticMethod() } }; new X().fff()", "error invoking host class method");
    testError("new io.jactl.HostClassTests.NewType('pre').process('abc')", "error invoking host class method");
    testError("new io.jactl.HostClassTests.NewType('pre', 1).process('abc')", "error invoking constructor for host class");
    testError("new io.jactl.HostClassTests.NewType(sleep(1,'pre')).process('abc')", "error invoking host class method");
    testError("io.jactl.HostClassTests.NewType x = new io.jactl.HostClassTests.NewType('pre'); x.process('abc')", "error invoking host class method");
    testError("io.jactl.HostClassTests.NewType x = new io.jactl.HostClassTests.NewType('pre'); x.'process'('abc')", "error invoking host class method");
    testError("def x = new io.jactl.HostClassTests.NewType('pre'); x.process('abc')", "error invoking host class method");
    testError("def x = new io.jactl.HostClassTests.NewType('pre'); def y = 'abc'; x.process(y)", "error invoking host class method");
    testError("def x = new io.jactl.HostClassTests.NewType('pre'); def f = x.process; f('abc')", "error invoking host class method");
    testError("io.jactl.HostClassTests.NewType x = new io.jactl.HostClassTests.NewType('pre'); x.staticMethod()", "error invoking host class method");
    testError("def x = new io.jactl.HostClassTests.NewType[1]; x[0] = new io.jactl.HostClassTests.NewType('newprefix'); x[0].process('abc')", "error invoking host class method");
    testError("def x = new io.jactl.HostClassTests.NewType[1]; x[0] = new io.jactl.HostClassTests.NewType('newprefix'); x[0].staticMethod()", "error invoking host class method");
    testError("io.jactl.HostClassTests.NewType[] x = new io.jactl.HostClassTests.NewType[1]; x[0] = new io.jactl.HostClassTests.NewType('newprefix'); x[0].staticMethod()", "error invoking host class method");
    testError("io.jactl.HostClassTests.NewType[] x = new io.jactl.HostClassTests.NewType[1]; x[0] = new io.jactl.HostClassTests.NewType('newprefix'); def y = x[0]; y.staticMethod()", "error invoking host class method");
    testError("def x = new io.jactl.HostClassTests.NewType('pre'); def f = x.process; f('abc')", "error invoking host class method");
    testError("def f = new io.jactl.HostClassTests.NewType('pre').process; f('abc')", "error invoking host class method");
    testError("io.jactl.HostClassTests.NewType.staticMethod()", "error invoking host class method");
    testError("def f = io.jactl.HostClassTests.NewType.staticMethod; f()", "error invoking host class method");
    testError("def f = io.jactl.HostClassTests.NewType.staticMethod2; f('abc')", "error invoking host class method");
    
    testError("class X { io.jactl.HostClassTests.NewType t }; new X(new io.jactl.HostClassTests.NewType('pre')).toJson()", "not available for host class");
    testError("io.jactl.HostClassTests.NewType f(io.jactl.HostClassTests.NewType t) { t }; f(new io.jactl.HostClassTests.NewType('pre')).toJson()", "not supported");
  }

  @Test public void baseClassAccess() {
    skipCheckpointTests = true;
    allowHostAccess = true;
    allowHostClassLookup = n -> n.startsWith("io.jactl.HostClassTests$NewType");
    testError("new io.jactl.HostClassTests.NewType('xxx').getClass() != null", "not an allowed host class");
    testError("new io.jactl.HostClassTests.NewType('xxx').baseMethod('xxx')", "not an allowed host class");
    allowHostClassLookup = n -> n.startsWith("io.jactl.HostClassTests");
    test("io.jactl.HostClassTests.NewType x = new io.jactl.HostClassTests.NewType('pre'); x.baseMethod2(x)", "baseMethod");
    test("io.jactl.HostClassTests.NewType x = new io.jactl.HostClassTests.NewType('pre'); x.baseMethod2(new io.jactl.HostClassTests.NewBaseType())", "baseMethod");
    test("new io.jactl.HostClassTests.NewType('xxx').baseMethod('xxx')", "baseMethod: xxx");
    test("def x = 'xxx'; new io.jactl.HostClassTests.NewType('xxx').baseMethod(x)", "baseMethod: xxx");
    test("def x = new io.jactl.HostClassTests.NewType('xxx'); x.baseMethod('xxx')", "baseMethod: xxx");
    test("def f = new io.jactl.HostClassTests.NewType('pre').baseMethod; f('abc')", "baseMethod: abc");
    test("def x = new io.jactl.HostClassTests.NewType('xxx'); x.baseMethod2('xxx')", "baseMethod: xxx");
    test("def x = new io.jactl.HostClassTests.NewType('pre'); def f = x.baseMethod; f('abc')", "baseMethod: abc");
    test("def f = new io.jactl.HostClassTests.NewType('pre').\"${'baseMethod'}\"; f('abc')", "baseMethod: abc");
    test("def x = new io.jactl.HostClassTests.NewType('pre'); def f = x.baseMethod; f('abc')", "baseMethod: abc");
    test("def x = new io.jactl.HostClassTests.NewType('pre'); def f = x.\"${'baseMethod'}\"; f('abc')", "baseMethod: abc");
    testError("def f = new io.jactl.HostClassTests.NewType('xxx').baseMethod2; f('xxx')", "multiple methods");
    testError("def f = new io.jactl.HostClassTests.NewType('xxx').\"${'baseMethod2'}\"; f('xxx')", "multiple methods");
    testError("def x = new io.jactl.HostClassTests.NewType('xxx'); def f = x.baseMethod2; f('xxx')", "multiple methods");
    testError("def x = new io.jactl.HostClassTests.NewType('xxx'); def f = x.\"${'baseMethod2'}\"; f('xxx')", "multiple methods");
    
    NewType.throwException = true;
    NewBaseType.throwException = true;
    testError("io.jactl.HostClassTests.NewType x = new io.jactl.HostClassTests.NewType('pre'); x.baseMethod2(x)", "error invoking host class method");
    testError("io.jactl.HostClassTests.NewType x = new io.jactl.HostClassTests.NewType('pre'); x.baseMethod2(new io.jactl.HostClassTests.NewBaseType())", "error invoking host class method");
    testError("new io.jactl.HostClassTests.NewType('xxx').baseMethod('xxx')", "error invoking host class method");
    testError("def x = 'xxx'; new io.jactl.HostClassTests.NewType('xxx').baseMethod(x)", "error invoking host class method");
    testError("def x = new io.jactl.HostClassTests.NewType('xxx'); x.baseMethod('xxx')", "error invoking host class method");
    testError("def x = new io.jactl.HostClassTests.NewType('xxx'); x.baseMethod2('xxx')", "error invoking host class method");
    testError("def x = new io.jactl.HostClassTests.NewType('pre'); def f = x.baseMethod; f('abc')", "error invoking host class method");
    testError("def f = new io.jactl.HostClassTests.NewType('pre').baseMethod; f('abc')", "error invoking host class method");
    testError("def x = new io.jactl.HostClassTests.NewType('pre'); def f = x.baseMethod; f('abc')", "error invoking host class method");
    testError("def x = new io.jactl.HostClassTests.NewType('pre'); def f = x.\"${'baseMethod'}\"; f('abc')", "error invoking host class method");
  }

  @Test public void importTests() {
    skipCheckpointTests = true;
    allowHostAccess = true;
    allowHostClassLookup = n -> n.startsWith("io.jactl.HostClassTests");
    testError("import io.jactl.HostClassTests.XXXNewType; new NewType('xyz').process('abc')", "host class not found: io.jactl.HostClassTests$XXXNewType");
    testError("import x.y.z.*; new XYZ('xyz')", "no such package");
    testError(Utils.listOf("package a.b; class X{}"), "import jactl.pkg.a.b.X; new X()", "expecting class name or valid package");
    test("import io.jactl.HostClassTests.NewType; new NewType('xyz').process('abc')", "xyz: abc");
    testError("import io.jactl.HostClassTests.*; def x = new NewType('xyz'); switch (x) { NewType -> 'NewType' }", "unexpected token '*'");
    test("import io.jactl.HostClassTests.NewBaseType; def x = new NewBaseType(); switch (x) { NewBaseType -> 'NewBaseType' }", "NewBaseType");
    testError("import io.jactl.*; def x = new HostClassTests.NewType()", "could not find public constructor");
    test("import io.jactl.*; def x = new HostClassTests.NewType('abc'); switch (x) { HostClassTests.NewBaseType -> 'NewBaseType' }", "NewBaseType");
    testError("import static io.jactl.HostClassTests.NewType.staticMethod as mmm; mmm()", "cannot use import static with a host class");
    testError("import io.jactl.*; new Jactl('xyz')", "unknown class");
    
    allowHostClassLookup = n -> true;
    testError("import io.jactl.*; new Jactl('xyz')", "could not find public constructor");
  }
  
  @Test public void switchExpressions() {
    skipCheckpointTests = true;
    allowHostAccess = true;
    allowHostClassLookup = n -> n.startsWith("io.jactl.HostClassTests");
    test("import io.jactl.HostClassTests.NewType; switch (new io.jactl.HostClassTests.NewType('pre')) { NewType -> 'NewType' }", "NewType");
    test("import io.jactl.HostClassTests.NewType; switch (new NewType('pre')) { NewType -> 'NewType' }", "NewType");
    test("import io.jactl.HostClassTests.NewType; switch (new NewType('pre')) { NewType -> 'NewType' }", "NewType");
    test("import io.jactl.HostClassTests.NewType; def x = new NewType('xyz'); switch (x) { NewType -> 'NewType' }", "NewType");
    test("import io.jactl.HostClassTests.NewType; def x = new NewType('xyz'); switch (x) { NewType a -> a.baseMethod('xxx') }", "baseMethod: xxx");
    test("import io.jactl.HostClassTests.NewType; def x = new NewType('xyz'); switch (x) { NewType a if a.baseMethod('xxx') == 'baseMethod: xxx' -> it.baseMethod('xxx') }", "baseMethod: xxx");
    test("import io.jactl.HostClassTests.NewType; def x = new NewType('xyz'); switch (x) { NewType a if a?.baseMethod('xxx') == 'baseMethod: xxx' -> it?.baseMethod('xxx') }", "baseMethod: xxx");
    test("import io.jactl.HostClassTests.NewType; def x = new NewType('xxx'); switch (x) { io.jactl.HostClassTests.NewBaseType -> 'NewBaseType' }", "NewBaseType");
  }
  
  @Test public void fields() {
    skipCheckpointTests = true;
    allowHostAccess = true;
    allowHostClassLookup = n -> n.startsWith("io.jactl.HostClassTests");
    testError("class X { io.jactl.HostClassTests.NewType x }; new X(new io.jactl.HostClassTest.NewType('abc')).x.process('xyz')", "unknown class 'io.jactl.HostClassTest'");
    testError("class X { io.jactl.HostClassTest.NewType x }; new X(new io.jactl.HostClassTest.NewType('abc')).x.process('xyz')", "unknown class 'io.jactl.HostClassTest'");
    testError("class X { io.jactl.HostClassTests.NewType x }; new X(new io.jactlxxxx.HostClassTest.NewType('abc')).x.process('xyz')", "unknown package 'io.jactlxxxx'");
    testError("class X { io.jactlxxxx.HostClassTests.NewType x }; new X(new io.jactl.HostClassTests.NewType('abc')).x.process('xyz')", "unknown package 'io.jactlxxxx'");
    test("class X { io.jactl.HostClassTests.NewType x }; new X(new io.jactl.HostClassTests.NewType('prefix')).x.process('xyz')", "prefix: xyz");
    test("class X { io.jactl.HostClassTests.NewType x }; new X(new io.jactl.HostClassTests.NewType('prefix'))?.x?.process('xyz')", "prefix: xyz");
    testError("class X { io.jactl.HostClassTests.NewType x }; new X([x:new io.jactl.HostClassTests.NewType('prefix')]).x.process('xyz')", "cannot cast");
    test("class X { io.jactl.HostClassTests.NewType x }; new X(x:new io.jactl.HostClassTests.NewType('prefix')).x.process('xyz')", "prefix: xyz");
    test("class X { io.jactl.HostClassTests.NewType x }; new X(x:new io.jactl.HostClassTests.NewType('prefix'))?.x?.process('xyz')", "prefix: xyz");
    test("class X { io.jactl.HostClassTests.NewType x }; def x = new X(x:new io.jactl.HostClassTests.NewType('prefix')); x.x.process('xyz')", "prefix: xyz");
    test("class X { io.jactl.HostClassTests.NewType x }; def x = new X(x:new io.jactl.HostClassTests.NewType('prefix')); x?.x?.process('xyz')", "prefix: xyz");
    test("class X { io.jactl.HostClassTests.NewType x }; ([x:new io.jactl.HostClassTests.NewType('prefix')] as X).x.process('xyz')", "prefix: xyz");
    test("class X { io.jactl.HostClassTests.NewType x }; ([x:new io.jactl.HostClassTests.NewType('prefix')] as X)?.x?.process('xyz')", "prefix: xyz");
    test("class X { io.jactl.HostClassTests.NewType x }; def x = [x:new io.jactl.HostClassTests.NewType('prefix')]; (x as X).x.process('xyz')", "prefix: xyz");
    test("class X { io.jactl.HostClassTests.NewType x }; def x = [x:new io.jactl.HostClassTests.NewType('prefix')]; (x as X)?.x?.process('xyz')", "prefix: xyz");
    test("class X { io.jactl.HostClassTests.NewType x }; class Y extends X { int i }; def y = new Y(new io.jactl.HostClassTests.NewType('prefix'), 3).x.process('xyz')", "prefix: xyz");
    test("class X { io.jactl.HostClassTests.NewType x }; class Y extends X { int i }; def y = new Y(new io.jactl.HostClassTests.NewType('prefix'), 3)?.x?.process('xyz')", "prefix: xyz");
    test("class X { io.jactl.HostClassTests.NewType x }; class Y extends X { int i }; def y = new Y(x:new io.jactl.HostClassTests.NewType('prefix'), i:3).x.process('xyz')", "prefix: xyz");
    test("class X { io.jactl.HostClassTests.NewType x }; class Y extends X { int i }; def y = new Y(x:new io.jactl.HostClassTests.NewType('prefix'), i:3)?.x?.process('xyz')", "prefix: xyz");
    test("class X { io.jactl.HostClassTests.NewType x }; class Y extends X { int i }; def y = [x:new io.jactl.HostClassTests.NewType('prefix'), i:3]; (y as Y).x.process('xyz')", "prefix: xyz");
    test("class X { io.jactl.HostClassTests.NewType x }; class Y extends X { int i }; def y = [x:new io.jactl.HostClassTests.NewType('prefix'), i:3]; (y as Y)?.x?.process('xyz')", "prefix: xyz");

    testError("import io.jactl.HostClassTests; class X { HostClassTests.NewType x }; new X(new HostClassTest.NewType('abc')).x.process('xyz')", "unknown class 'HostClassTest'");
    test("import io.jactl.HostClassTests.NewType; class X { NewType x }; new X(new NewType('abc')).x.process('xyz')", "abc: xyz");
    test("import io.jactl.HostClassTests.NewType; class X { NewType x }; new X(new NewType('abc'))?.x?.process('xyz')", "abc: xyz");
    test("import io.jactl.HostClassTests; class X { HostClassTests.NewType x }; new X(new HostClassTests.NewType('abc')).x.process('xyz')", "abc: xyz");
    test("import io.jactl.HostClassTests; class X { HostClassTests.NewType x }; new X(new HostClassTests.NewType('abc'))?.x?.process('xyz')", "abc: xyz");
    test("import io.jactl.*; class X { HostClassTests.NewType x }; new X(new HostClassTests.NewType('abc')).x.process('xyz')", "abc: xyz");
    test("import io.jactl.*; class X { HostClassTests.NewType x }; new X(new HostClassTests.NewType('abc'))?.x?.process('xyz')", "abc: xyz");
    testError("import io.jactl.HostClassTests; class X { HostClassTests.NewType x }; new X([x:new HostClassTests.NewType('prefix')]).x.process('xyz')", "cannot cast");
    testError("import io.jactl.HostClassTests; class X { HostClassTests.NewType x }; new X([x:new HostClassTests.NewType('prefix')])?.x?.process('xyz')", "cannot cast");
    testError("import io.jactl.HostClassTests.NewType; class X { NewType x }; new X([x:new NewType('prefix')]).x.process('xyz')", "cannot cast");
    testError("import io.jactl.HostClassTests.NewType; class X { NewType x }; new X([x:new NewType('prefix')])?.x?.process('xyz')", "cannot cast");
    test("import io.jactl.HostClassTests; class X { HostClassTests.NewType x }; new X(x:new HostClassTests.NewType('prefix')).x.process('xyz')", "prefix: xyz");
    test("import io.jactl.HostClassTests.NewType; class X { NewType x }; new X(x:new NewType('prefix')).x.process('xyz')", "prefix: xyz");
    test("import io.jactl.HostClassTests.NewType; class X { NewType x }; new X(x:new NewType('prefix'))?.x?.process('xyz')", "prefix: xyz");
    test("import io.jactl.HostClassTests.NewType; class X { NewType x }; def x = [x:new NewType('prefix')]; (x as X).x.process('xyz')", "prefix: xyz");
    test("import io.jactl.HostClassTests.NewType; class X { NewType x }; def x = [x:new NewType('prefix')]; (x as X)?.x?.process('xyz')", "prefix: xyz");
    test("import io.jactl.*; class X { HostClassTests.NewType x }; class Y extends X { int i }; def y = new Y(new HostClassTests.NewType('prefix'), 3).x.process('xyz')", "prefix: xyz");
    test("import io.jactl.*; class X { HostClassTests.NewType x }; class Y extends X { int i }; def y = new Y(new HostClassTests.NewType('prefix'), 3)?.x?.process('xyz')", "prefix: xyz");
    test("import io.jactl.HostClassTests.NewType; class X { NewType x }; class Y extends X { int i }; def y = new Y(x:new NewType('prefix'), i:3).x.process('xyz')", "prefix: xyz");
    test("import io.jactl.HostClassTests.NewType; class X { NewType x }; class Y extends X { int i }; def y = new Y(x:new NewType('prefix'), i:3)?.x?.process('xyz')", "prefix: xyz");
    test("import io.jactl.*; class X { HostClassTests.NewBaseType x }; class Y extends X { int i }; def y = new Y(x:new HostClassTests.NewType('prefix'), i:3).x.baseMethod('xyz')", "baseMethod: xyz");
    test("import io.jactl.*; class X { HostClassTests.NewBaseType x }; class Y extends X { int i }; def y = new Y(x:new HostClassTests.NewType('prefix'), i:3)?.x?.baseMethod('xyz')", "baseMethod: xyz");
    
    NewType.throwException = true;
    NewBaseType.throwException = true;
    testError("import io.jactl.HostClassTests; class X { HostClassTests.NewType x }; new X(x:new HostClassTests.NewType('prefix')).x.process('xyz')", "error invoking host class method");
    testError("import io.jactl.HostClassTests; class X { HostClassTests.NewType x }; new X(x:new HostClassTests.NewType('prefix'))?.x?.process('xyz')", "error invoking host class method");
    testError("import io.jactl.HostClassTests.NewType; class X { NewType x }; new X(x:new NewType('prefix')).x.process('xyz')", "error invoking host class method");
    testError("import io.jactl.HostClassTests.NewType; class X { NewType x }; def x = [x:new NewType('prefix')]; (x as X).x.process('xyz')", "error invoking host class method");
    testError("import io.jactl.*; class X { HostClassTests.NewType x }; class Y extends X { int i }; def y = new Y(new HostClassTests.NewType('prefix'), 3).x.process('xyz')", "error invoking host class method");
    testError("import io.jactl.HostClassTests.NewType; class X { NewType x }; class Y extends X { int i }; def y = new Y(x:new NewType('prefix'), i:3).x.process('xyz')", "error invoking host class method");
    testError("import io.jactl.*; class X { HostClassTests.NewBaseType x }; class Y extends X { int i }; def y = new Y(x:new HostClassTests.NewType('prefix'), i:3).x.baseMethod('xyz')", "error invoking host class method");
  }
  
  @Test public void parametersAndReturnTypes() {
    skipCheckpointTests = true;
    allowHostAccess = true;
    allowHostClassLookup = n -> n.startsWith("io.jactl.HostClassTests");
    test("io.jactl.HostClassTests.NewType f() { new io.jactl.HostClassTests.NewType('prefix') }; f().process('xyz');",  "prefix: xyz");
    test("import io.jactl.HostClassTests; HostClassTests.NewType f() { new HostClassTests.NewType('prefix') }; f().process('xyz');",  "prefix: xyz");
    test("import io.jactl.HostClassTests.NewType; NewType f() { new NewType('prefix') }; f().process('xyz');",  "prefix: xyz");
    test("String f(io.jactl.HostClassTests.NewType n) { n.process('xyz') }; f(new io.jactl.HostClassTests.NewType('prefix'));",  "prefix: xyz");
    testError("class X{}; X f(io.jactl.HostClassTests.NewType n) { n.process('xyz') }; f(new io.jactl.HostClassTests.NewType('prefix'));",  "String not compatible");
    test("class X { String f(io.jactl.HostClassTests.NewBaseType n) { n.baseMethod('xyz') } }; new X().f(new io.jactl.HostClassTests.NewType('prefix'));",  "baseMethod: xyz");
    test("import io.jactl.HostClassTests.NewType; NewType n = new NewType('xxx'); n.listMethod([1,2,3])", Utils.listOf(1,2,3));
    test("import io.jactl.HostClassTests.NewType; NewType n = new NewType('xxx'); def f = n.listMethod; f([1,2,3])", Utils.listOf(1,2,3));
    test("import io.jactl.HostClassTests.NewType; NewType.staticListMethod([1,2,3])", Utils.listOf(1,2,3));
    test("import io.jactl.HostClassTests.NewType; def f = NewType.staticListMethod; f([1,2,3])", Utils.listOf(1,2,3));
    test("import io.jactl.HostClassTests.NewType; NewType n = new NewType('xxx'); n.listMethod2([1,2,3], 'a')", Utils.listOf(1,2,3));
    test("import io.jactl.HostClassTests.NewType; NewType n = new NewType('xxx'); def f = n.listMethod2; f([1,2,3], 'a')", Utils.listOf(1,2,3));
    test("import io.jactl.HostClassTests.NewType; NewType n = new NewType('xxx'); def f = n.listMethod2; f([[1,2,3], 'a'])", Utils.listOf(1,2,3));
    test("import io.jactl.HostClassTests.NewType; NewType.staticListMethod2([1,2,3], 'a')", Utils.listOf(1,2,3));
    test("import io.jactl.HostClassTests.NewType; def f = NewType.staticListMethod2; f([1,2,3], 'a')", Utils.listOf(1,2,3));
    test("import io.jactl.HostClassTests.NewType; def f = NewType.staticListMethod2; f([[1,2,3], 'a'])", Utils.listOf(1,2,3));
    test("import io.jactl.HostClassTests.NewType; NewType n = new NewType('xxx'); n.listMethod3(1,2,3)", Utils.listOf(1,2,3));
    test("import io.jactl.HostClassTests.NewType; NewType n = new NewType('xxx'); def f = n.listMethod3; f(1,2,3)", Utils.listOf(1,2,3));
    test("import io.jactl.HostClassTests.NewType; NewType n = new NewType('xxx'); def f = n.listMethod3; f([1,2,3])", Utils.listOf(1,2,3));
    test("import io.jactl.HostClassTests.NewType; NewType n = new NewType('xxx'); n.process2(1L,2)", "xxx: 1: 2");
    test("import io.jactl.HostClassTests.NewType; NewType n = new NewType('xxx'); def x = n; x.process2(1L,2)", "xxx: 1: 2");
  }
  
  @Test public void javaTypes() {
    skipCheckpointTests = true;
    allowHostAccess = true;
    allowHostClassLookup = n -> true;
    useAsyncDecorator = false;
    test("import java.lang.String; new java.lang.String('abc')", "abc");
    test("import java.lang.String as X; new X('abc')", "abc");
    test("new java.lang.String('abc')", "abc");
    test("java.lang.Math.min(1,2)", 1);
    test("import java.lang.Math; Math.min(1,2)", 1);
    test("io.jactl.HostClassTests.NewType x; x.staticMethod()", "static");
    test("io.jactl.HostClassTests.NewType x; x.staticProcessMap([:])", null);
    testError("new java.io.File('/dev/null').text", "could not find public method");
  }
  
  @Test public void typedGlobals() {
    JactlContext ctx = JactlContext.create().allowHostAccess(true).allowHostClassLookup(true).build();
    JactlScript script = Jactl.compileScript("x.process('abc')", new HashMap() {{ put("x", Jactl.type(NewType.class)); }}, ctx);
    assertEquals("pre: abc", script.eval(new HashMap() {{ put("x", new NewType("pre")); }}));
    script = Jactl.compileScript("x.process('abc')", new HashMap() {{ put("x", Jactl.type(NewInterface.class)); }}, ctx);
    assertEquals("pre: abc", script.eval(new HashMap() {{ put("x", new NewType("pre")); }}));
  }

  @Test public void globalInterfaceVarDisallowedClass() {
    JactlContext ctx = JactlContext.create().allowHostAccess(true).allowHostClassLookup(n -> n.equals(NewInterface.class.getName())).build();
    try {
      JactlScript script = Jactl.compileScript("x.process('abc')", new HashMap() {{ put("x", Jactl.type(NewType.class)); }}, ctx);
      script.eval(new HashMap() {{ put("x", new NewType("pre")); }});
      fail("Expected error");
    }
    catch (RuntimeException e) {
      assertTrue(e.getMessage().contains("not an allowed"));
    }
  }

  @Test public void globalInterfaceVarAllowedClass() {
    JactlContext ctx = JactlContext.create().allowHostAccess(true).allowHostClassLookup(n -> n.startsWith("io.jactl.HostClassTests")).build();
    JactlScript script = Jactl.compileScript("x.process('abc')", new HashMap() {{ put("x", Jactl.type(NewType.class)); }}, ctx);
    assertEquals("pre: abc", script.eval(new HashMap() {{ put("x", new NewType("pre")); }}));
  }

  @Test public void hostMethodNullArg() {
    skipCheckpointTests = true;
    allowHostAccess = true;
    allowHostClassLookup = n -> n.startsWith("io.jactl.HostClassTests");
    globals.put("bindingVar", new NewType("prefix"));
    test("def x = new io.jactl.HostClassTests.NewType('prefix'); x.process(null)", "prefix: null");
    test("bindingVar.process(null)", "prefix: null");
    test("def y = bindingVar; y.process(null)", "prefix: null");
    testError("def y = bindingVar; def m = [:]; y.processMap(null)", "NullPointerException");
    test("def y = bindingVar; y.listMethod(null)", null);
    test("def y = bindingVar; y.process2(null)", "prefix: null");
    testError("def y = bindingVar; y.process2(null, 1)", "matching argument types");
    test("def x = new io.jactl.HostClassTests.NewType('prefix'); x.process2(null); x.process2(1,2)", "prefix: 1: 2");
    testError("def x = new io.jactl.HostClassTests.NewType('prefix'); x.process2([a:1],2)", "could not find public method");
  }

  private Object evalTyped(JactlContext ctx, String code, Class<?> declared, Object value) {
    JactlScript script = Jactl.compileScript(code, new HashMap() {{ put("x", Jactl.type(declared)); }}, ctx);
    Object result = script.eval(new HashMap() {{ put("x", value); }});
    Object result2 = script.eval(new HashMap() {{ put("x", value); }});
    checkEqual(result, result2);
    return result2;
  }

  private static void assertNotAllowed(Runnable r) {
    try { 
      r.run();
      fail("Expected error");
    }
    catch (RuntimeException e) {
      assertTrue(e.getMessage().contains("not allowed") || e.getMessage().contains("not an allowed class"), e.getMessage());
    }
  }

  private static void assertError(String msg, Runnable r) {
    try { 
      r.run();
      fail("Expected error");
    }
    catch (RuntimeException e) {
      assertTrue(e.getMessage().toLowerCase().contains(msg.toLowerCase()));
    }
  }

  public static class DisallowedSubType extends NewType {
    public DisallowedSubType(String prefix) { super(prefix); }
    @Override public String process(String x) { return "DisallowedSubType ran: " + x; }
  }

  @Test public void typedGlobalDisallowedRuntimeSubclass() {
    for (Pair<Boolean, Boolean> indyAliasedGlobals : new Pair[]{Pair.of(true, true), Pair.of(true, false), Pair.of(false, false), Pair.of(false, true)}) {
      boolean indy    = indyAliasedGlobals.first;
      boolean aliases = indyAliasedGlobals.second;
      JactlContext ctx = JactlContext.create().invokeDynamic(indy).allowHostAccess(true)
                                     .allowHostClassLookup(n -> n.equals(NewType.class.getName()) || n.equals(NewBaseType.class.getName()) || n.equals(NewInterface.class.getName()))
                                     .localAliasesForGlobals(aliases)
                                     .build();
      assertEquals("pre: abc", evalTyped(ctx, "x.process('abc')", NewType.class, new NewType("pre")));
      assertNotAllowed(() -> evalTyped(ctx, "x.process('abc')", Object.class, new DisallowedSubType("pre")));
      assertNotAllowed(() -> evalTyped(ctx, "x.process('abc')", NewType.class, new DisallowedSubType("pre")));
      assertNotAllowed(() -> evalTyped(ctx, "x.process('abc')", NewInterface.class, new DisallowedSubType("pre")));
      assertNotAllowed(() -> evalTyped(ctx, "x.process2('abc')", NewType.class, new DisallowedSubType("pre")));
      assertNotAllowed(() -> evalTyped(ctx, "def y = x; y.process('abc')", NewType.class, new DisallowedSubType("pre")));
      assertNotAllowed(() -> evalTyped(ctx, "def f = x.process; f('abc')", NewType.class, new DisallowedSubType("pre")));
    }
  }
  
  public static class BoxedType {
    public String unboxedI(int i)            { return "unboxedI(" + i + ")"; }
    public String boxedI(Integer i)          { return "boxedI(" + i + ")"; }
    public String boxedL(Long l)             { return "boxedL(" + l + ")"; }
    public String boxedD(Double d)           { return "boxedD(" + d + ")"; }
    public String unboxedB(boolean b)        { return "unboxedB(" + b + ")"; }
    public String boxedB(Boolean b)          { return "boxedB(" + b + ")"; }
    public String boxed2(Integer i, Long l)  { return "boxed2(" + i + "," + l + ")"; }
    public Boolean retNullBool()             { return null; }
    public Integer retNullInt()              { return null; }
    public char unboxedChar(char c)          { return c; }
    public Character boxedChar(Character c)  { return c; }
    public short unboxedShort(short s)       { return s; }
    public Short boxedShort(Short s)         { return s; }
    public float unboxedFloat(float f)       { return f; }
    public Float boxedFloat(Float f)         { return f; }
    public Object boxedCharObject(Character c)  { return c; }
    public Object boxedShortObject(Short s)     { return s; }
    public Object boxedFloatObject(Float f)     { return f; }
    public Number boxedShortNumber(Short s)     { return s; }
    public Number boxedFloatNumber(Float f )    { return f; }
    public Number numberArg(Number n)           { return n; }
    public char[] charArray(char[] a)           { return a; }
    public char[] retCharArray(char a)          { return new char[] { a }; }
    public boolean isDigit(char c)              { return Character.isDigit(c); }
    public boolean isDigit(int c)               { return Character.isDigit(c); }
    public int[] intArray(int[] a)              { return a; }
    public Integer[] boxedIntArray(Integer[] a) { return a; }
  }

  @Test public void typedGlobalBoxedParams() {
    for (boolean indy : new boolean[]{ true, false }) {
      JactlContext ctx = JactlContext.create().invokeDynamic(indy).allowHostAccess(true)
                                     .allowHostClassLookup(n -> n.startsWith("io.jactl.HostClassTests"))
                                     .checkClasses(true)
                                     .build();
      BoxedType b = new BoxedType();
      assertEquals("unboxedB(true)", evalTyped(ctx, "x.unboxedB(true)", BoxedType.class, b));
      assertEquals("boxedB(true)",   evalTyped(ctx, "x.boxedB(true)", BoxedType.class, b));
      assertEquals("boxedB(false)",  evalTyped(ctx, "boolean f = false; x.boxedB(f)", BoxedType.class, b));
      assertEquals("boxedI(null)",   evalTyped(ctx, "x.boxedI(null)", BoxedType.class, b));
      assertEquals("boxedB(null)",   evalTyped(ctx, "x.boxedB(null)", BoxedType.class, b));
      assertEquals("boxedI(null)",   evalTyped(ctx, "def n = null; x.boxedI(n)", BoxedType.class, b));
      assertEquals("boxedI(3)",      evalTyped(ctx, "x.boxedI(3)", BoxedType.class, b));
      assertEquals("boxedI(4)",      evalTyped(ctx, "int i = 4; x.boxedI(i)", BoxedType.class, b));
      assertEquals("boxedL(3)",      evalTyped(ctx, "x.boxedL(3)", BoxedType.class, b));
      assertEquals("boxedD(1.5)",    evalTyped(ctx, "x.boxedD(1.5D)", BoxedType.class, b));
      assertEquals("boxed2(1,2)",    evalTyped(ctx, "x.boxed2(1, 2L)", BoxedType.class, b));
      assertEquals("boxedI(3)",      evalTyped(ctx, "def y = x; y.boxedI(3)", BoxedType.class, b));
      assertEquals(null,             evalTyped(ctx, "x.retNullInt()", BoxedType.class, b));
      assertEquals("n",              evalTyped(ctx, "x.retNullBool() ? 'y' : 'n'", BoxedType.class, b));
      assertEquals("boxedI(123)",    evalTyped(ctx, "x.boxedI(123L)",  BoxedType.class, b));
      assertEquals("unboxedI(123)",  evalTyped(ctx, "def y = x ; y.unboxedI(123L)",  BoxedType.class, b));
      assertEquals("boxedI(123)",    evalTyped(ctx, "def y = x ; y.boxedI(123L)",  BoxedType.class, b));
      assertEquals("[1, 2, 3]",      evalTyped(ctx, "x.intArray([1,2,3] as int[]).toString()",  BoxedType.class, b));
      assertEquals("[1, 2, 3]",      evalTyped(ctx, "x.boxedIntArray([1,2,3] as int[]).toString()",  BoxedType.class, b));
      try {
        evalTyped(ctx, "x.retNullInt() + 1", BoxedType.class, b);
        fail("Expected error");
      }
      catch (JactlError e) {
        assertTrue(e.getMessage().toLowerCase().contains("null"), e.getMessage());
      }
    }
  }
  
  @Test public void charShortFloatTypes() {
    for (boolean indy : new boolean[]{ true, false }) {
      JactlContext ctx = JactlContext.create().invokeDynamic(indy).allowHostAccess(true)
                                     .allowHostClassLookup(n -> n.startsWith("io.jactl.HostClassTests"))
                                     .checkClasses(true)
                                     //.debug(1)
                                     .build();
      BoxedType b = new BoxedType();
      assertEquals(12345,    evalTyped(ctx, "x.numberArg(12345)",  BoxedType.class, b));

      assertEquals(true,     evalTyped(ctx, "x.isDigit('5')",  BoxedType.class, b));
      
      assertEquals(12345,    evalTyped(ctx, "x.unboxedShort(12345)",  BoxedType.class, b));
      assertEquals(12345,    evalTyped(ctx, "x.boxedShort(12345)",  BoxedType.class, b));
      assertEquals(12345,    evalTyped(ctx, "def y = x; y.unboxedShort(12345)",  BoxedType.class, b));
      assertEquals(12345,    evalTyped(ctx, "def y = x; y.boxedShort(12345)",  BoxedType.class, b));
      assertEquals(12345,    evalTyped(ctx, "def f = x.unboxedShort; f(12345)",  BoxedType.class, b));
      assertEquals(12345,    evalTyped(ctx, "def f = x.boxedShort; f(12345)",  BoxedType.class, b));
      assertEquals(12345,    evalTyped(ctx, "def y = x; def f = y.unboxedShort; f(12345)",  BoxedType.class, b));
      assertEquals(12345,    evalTyped(ctx, "def y = x; def f = y.boxedShort; f(12345)",  BoxedType.class, b));

      assertEquals(12346,    evalTyped(ctx, "x.unboxedShort(12345) + 1",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "x.boxedShort(12345) + 1",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "def y = x; y.unboxedShort(12345) + 1",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "def y = x; y.boxedShort(12345) + 1",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "def f = x.unboxedShort; f(12345) + 1",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "def f = x.boxedShort; f(12345) + 1",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "def y = x; def f = y.unboxedShort; f(12345) + 1",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "def y = x; def f = y.boxedShort; f(12345) + 1",  BoxedType.class, b));

      assertEquals(12345,    evalTyped(ctx, "x.boxedShortObject(12345)",  BoxedType.class, b));
      assertEquals(12345,    evalTyped(ctx, "def y = x; y.boxedShortObject(12345)",  BoxedType.class, b));
      assertEquals(12345,    evalTyped(ctx, "def f = x.boxedShortObject; f(12345)",  BoxedType.class, b));
      assertEquals(12345,    evalTyped(ctx, "def y = x; def f = y.boxedShortObject; f(12345)",  BoxedType.class, b));
      assertEquals(12345,    evalTyped(ctx, "x.boxedShortNumber(12345)",  BoxedType.class, b));
      assertEquals(12345,    evalTyped(ctx, "def y = x; y.boxedShortNumber(12345)",  BoxedType.class, b));
      assertEquals(12345,    evalTyped(ctx, "def f = x.boxedShortNumber; f(12345)",  BoxedType.class, b));
      assertEquals(12345,    evalTyped(ctx, "def y = x; def f = y.boxedShortNumber; f(12345)",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "x.boxedShortObject(12345) + 1",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "def y = x; y.boxedShortObject(12345) + 1",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "def f = x.boxedShortObject; f(12345) + 1",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "def y = x; def f = y.boxedShortObject; f(12345) + 1",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "x.boxedShortNumber(12345) + 1",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "def y = x; y.boxedShortNumber(12345) + 1",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "def f = x.boxedShortNumber; f(12345) + 1",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "def y = x; def f = y.boxedShortNumber; f(12345) + 1",  BoxedType.class, b));

      assertEquals(12345.0D,    evalTyped(ctx, "x.unboxedFloat(12345)",  BoxedType.class, b));
      assertEquals(12345.0D,    evalTyped(ctx, "x.boxedFloat(12345)",  BoxedType.class, b));
      assertEquals(12345.0D,    evalTyped(ctx, "def y = x; y.unboxedFloat(12345)",  BoxedType.class, b));
      assertEquals(12345.0D,    evalTyped(ctx, "def y = x; y.boxedFloat(12345)",  BoxedType.class, b));
      assertEquals(12345.0D,    evalTyped(ctx, "def f = x.unboxedFloat; f(12345)",  BoxedType.class, b));
      assertEquals(12345.0D,    evalTyped(ctx, "def f = x.boxedFloat; f(12345)",  BoxedType.class, b));
      assertEquals(12345.0D,    evalTyped(ctx, "def y = x; def f = y.unboxedFloat; f(12345)",  BoxedType.class, b));
      assertEquals(12345.0D,    evalTyped(ctx, "def y = x; def f = y.boxedFloat; f(12345)",  BoxedType.class, b));

      assertEquals(12346.0D,    evalTyped(ctx, "x.unboxedFloat(12345) + 1",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "x.boxedFloat(12345) + 1",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "def y = x; y.unboxedFloat(12345) + 1",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "def y = x; y.boxedFloat(12345) + 1",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "def f = x.unboxedFloat; f(12345) + 1",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "def f = x.boxedFloat; f(12345) + 1",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "def y = x; def f = y.unboxedFloat; f(12345) + 1",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "def y = x; def f = y.boxedFloat; f(12345) + 1",  BoxedType.class, b));

      assertEquals(12345.0D,    evalTyped(ctx, "x.boxedFloatObject(12345)",  BoxedType.class, b));
      assertEquals(12345.0D,    evalTyped(ctx, "def y = x; y.boxedFloatObject(12345)",  BoxedType.class, b));
      assertEquals(12345.0D,    evalTyped(ctx, "def f = x.boxedFloatObject; f(12345)",  BoxedType.class, b));
      assertEquals(12345.0D,    evalTyped(ctx, "def y = x; def f = y.boxedFloatObject; f(12345)",  BoxedType.class, b));
      assertEquals(12345.0D,    evalTyped(ctx, "x.boxedFloatNumber(12345)",  BoxedType.class, b));
      assertEquals(12345.0D,    evalTyped(ctx, "def y = x; y.boxedFloatNumber(12345)",  BoxedType.class, b));
      assertEquals(12345.0D,    evalTyped(ctx, "def f = x.boxedFloatNumber; f(12345)",  BoxedType.class, b));
      assertEquals(12345.0D,    evalTyped(ctx, "def y = x; def f = y.boxedFloatNumber; f(12345)",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "x.boxedFloatObject(12345) + 1",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "def y = x; y.boxedFloatObject(12345) + 1",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "def f = x.boxedFloatObject; f(12345) + 1",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "def y = x; def f = y.boxedFloatObject; f(12345) + 1",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "x.boxedFloatNumber(12345) + 1",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "def y = x; y.boxedFloatNumber(12345) + 1",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "def f = x.boxedFloatNumber; f(12345) + 1",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "def y = x; def f = y.boxedFloatNumber; f(12345) + 1",  BoxedType.class, b));

      assertEquals(12345,    evalTyped(ctx, "x.numberArg(12345)",  BoxedType.class, b));
      assertEquals(new BigDecimal("12345.0"),    evalTyped(ctx, "x.numberArg(12345.0)",  BoxedType.class, b));
      assertEquals(12345.0D,    evalTyped(ctx, "x.numberArg(12345.0D)",  BoxedType.class, b));
      assertEquals(12346,    evalTyped(ctx, "x.numberArg(12345) + 1",  BoxedType.class, b));
      assertEquals(new BigDecimal("12346.0"),    evalTyped(ctx, "x.numberArg(12345.0) + 1",  BoxedType.class, b));
      assertEquals(12346.0D,    evalTyped(ctx, "x.numberArg(12345.0D) + 1",  BoxedType.class, b));
      
      assertEquals("X",    evalTyped(ctx, "x.unboxedChar('X')",  BoxedType.class, b));
      assertEquals("X",    evalTyped(ctx, "x.boxedChar('X')",  BoxedType.class, b));
      assertEquals("X",    evalTyped(ctx, "def y = x; y.unboxedChar('X')",  BoxedType.class, b));
      assertEquals("X",    evalTyped(ctx, "def y = x; y.boxedChar('X')",  BoxedType.class, b));
      assertEquals("X",    evalTyped(ctx, "def f = x.unboxedChar; f('X')",  BoxedType.class, b));
      assertEquals("X",    evalTyped(ctx, "def f = x.boxedChar; f('X')",  BoxedType.class, b));
      assertEquals("X",    evalTyped(ctx, "def y = x; def f = y.unboxedChar; f('X')",  BoxedType.class, b));
      assertEquals("X",    evalTyped(ctx, "def y = x; def f = y.boxedChar; f('X')",  BoxedType.class, b));
      try {
        evalTyped(ctx, "x.unboxedChar('😁')", BoxedType.class, b);
        fail("Expected error");
      }
      catch (JactlError e) {
        assertTrue(e.getMessage().toLowerCase().contains("string cannot be converted to char"), e.getMessage());
      }
      try {
        evalTyped(ctx, "x.boxedChar('😁')", BoxedType.class, b);
        fail("Expected error");
      }
      catch (JactlError e) {
        assertTrue(e.getMessage().toLowerCase().contains("string cannot be converted to char"), e.getMessage());
      }
      try {
        evalTyped(ctx, "def v = '😁'; x.boxedChar(v)", BoxedType.class, b);
        fail("Expected error");
      }
      catch (JactlError e) {
        assertTrue(e.getMessage().toLowerCase().contains("string cannot be converted to char"), e.getMessage());
      }
      try {
        evalTyped(ctx, "def v = '😁'; def y = x; y.boxedChar(v)", BoxedType.class, b);
        fail("Expected error");
      }
      catch (JactlError e) {
        assertTrue(e.getMessage().toLowerCase().contains("cannot be converted"), e.getMessage());
      }
      try {
        evalTyped(ctx, "def v = '😁'; def f = x.boxedChar; f(v)", BoxedType.class, b);
        fail("Expected error");
      }
      catch (JactlError e) {
        assertTrue(e.getMessage().toLowerCase().contains("cannot be converted"), e.getMessage());
      }
    }
  }
  
  @Test public void charArrays() {
    for (boolean indy : new boolean[]{true, false}) {
      JactlContext ctx = JactlContext.create().invokeDynamic(indy).allowHostAccess(true)
                                     .allowHostClassLookup(n -> n.startsWith("io.jactl.HostClassTests"))
                                     .checkClasses(true)
                                     //.debug(1)
                                     .build();
      BoxedType b = new BoxedType();
      checkEqual(new char[]{ 'a','b','c','d','e','f'}, evalTyped(ctx, "x.charArray('abcdef')", BoxedType.class, b));
      checkEqual(new char[]{ 'a','b','c','d','e','f'}, evalTyped(ctx, "def y = x; y.charArray('abcdef')", BoxedType.class, b));
      checkEqual(new char[]{ 'a','b','c','d','e','f'}, evalTyped(ctx, "def f = x.charArray; f('abcdef')", BoxedType.class, b));
      checkEqual(new char[]{ 'a','b','c','d','e','f'}, evalTyped(ctx, "def y = x; def f = y.charArray; f('abcdef')", BoxedType.class, b));
      checkEqual('X', evalTyped(ctx, "x.retCharArray('X')[0]", BoxedType.class, b));
      checkEqual('Y', evalTyped(ctx, "def r = x.retCharArray('X'); r[0] = 'Y'; r[0]", BoxedType.class, b));
    }
  }

  public static class OverloadType {
    public String m(Map x)                { return "m(Map)"; }
    public String m(Object x)             { return "m(Object)"; }
    public String s(String x)             { return "s(String)"; }
    public String s(Object x)             { return "s(Object)"; }
    public String l(List x)               { return "l(List)"; }
    public String l(Collection x)         { return "l(Collection)"; }
    public String fx(int x)               { return "fx(int)"; }
    public String fx(double x)            { return "fx(double)"; }
    public int intp(int p)                { return p; }
    public String ov(int x)               { return "ov(int)"; }
    public String ov(short x)             { return "ov(short)"; }
    public String va(String... xs)        { return "va" + Arrays.toString(xs); }
    public String vb(int a, String... xs) { return "vb" + a + Arrays.toString(xs); }
    public int min(int a, int b)          { return Math.min(a, b); }
    public long min(long a, long b)       { return Math.min(a, b); }
    public float min(float a, float b)    { return Math.min(a, b); }
    public double min(double a, double b) { return Math.min(a, b); }
    public String v;
    public OverloadType() {}
    public OverloadType(int i) { v = "i=" + i; }
    public OverloadType(Object d) { v = "d=" + d; }
    public OverloadType(short s, float f, char c) { v = s + "/" + f + "/" + c; }
    public OverloadType(short s, String str, char c) { v = s + "/" + str + "/" + c; }
    public OverloadType(short s, Map m, char c) { v = s + "/" + m + "/" + c; }
    public OverloadType(short s, float f, char c, String... str) { v = s + "/" + f + "/" + c + "/str" + Arrays.toString(str); }
    public OverloadType(short s, float f, char c, Object... obj) { v = s + "/" + f + "/" + c + "/obj" + Arrays.toString(obj); }
    public String getV() { return v; }
    public String bc(Character c)          { return "bc(" + (c == null ? null : c.toString()) + ")"; }
    public String vn(Object... p)          { return "vnObject" + p.length; }
    public String vn(String... p)          { return "vnString" + p.length; }
    public boolean bool(boolean b)         { return b; }
    public String vo(Object... xs)        { return xs == null ? "nullArr" : "vo" + xs.length + Arrays.toString(xs); }
    public String vs(String... xs)        { return xs == null ? "nullArr" : "vs" + Arrays.toString(xs); }
    public String vl(long... xs)          { return "vl" + Arrays.toString(xs); }
    public String vd(long a, double... xs){ return "vd" + a + Arrays.toString(xs); }
    public String vi(int... xs)           { return "vi" + Arrays.toString(xs); }
    public String vby(byte... xs)         { return "vby" + Arrays.toString(xs); }
    public String vc(char... xs)          { return "vc" + Arrays.toString(xs); }
    public String vf(float... xs)         { return "vf" + Arrays.toString(xs); }
    public String vh(short... xs)         { return "vh" + Arrays.toString(xs); }
    public String h(Float x)              { return "h(Float)"; }
    public String h(Object x)             { return "h(Object)"; }
    public String k(Long x)               { return "k(Long)"; }
    public String k(Object x)             { return "k(Object)"; }
    
    public static String sv(String f, Object... xs) { return "sv" + f + Arrays.toString(xs); }
    public static String[] strArr()       { return new String[]{ "p", "q" }; }
    public static Object[] objArr()       { return new Object[]{ 1, 2 }; }
  }

  @Test public void hostOverloadResolution() {
    for (boolean indy : new boolean[]{ true, false }) {
      JactlContext ctx = JactlContext.create().invokeDynamic(indy).allowHostAccess(true)
                                     .allowHostClassLookup(n -> n.startsWith("io.jactl.HostClassTests") || n.startsWith("java.lang."))
                                     .checkClasses(true)
                                     .build();
      OverloadType o = new OverloadType();
      
      assertEquals("m(Map)",     evalTyped(ctx, "x.m([a:1])", OverloadType.class, o));
      assertEquals("m(Object)",  evalTyped(ctx, "x.m('s')", OverloadType.class, o));
      assertEquals("m(Object)",  evalTyped(ctx, "x.m(1)", OverloadType.class, o));
      assertEquals("s(String)",  evalTyped(ctx, "x.s('a')", OverloadType.class, o));
      assertEquals("s(String)",  evalTyped(ctx, "def a = 'a'; x.s(a)", OverloadType.class, o));
      assertEquals("s(Object)",  evalTyped(ctx, "x.s(1)", OverloadType.class, o));
      assertEquals("s(Object)",  evalTyped(ctx, "x.s([1])", OverloadType.class, o));
      assertEquals("l(List)",    evalTyped(ctx, "x.l([1])", OverloadType.class, o));
      assertEquals("x",          evalTyped(ctx, "java.lang.String.valueOf('x')", OverloadType.class, o));
      assertEquals("1",          evalTyped(ctx, "java.lang.String.valueOf(1)", OverloadType.class, o));

      assertEquals(1.5,          evalTyped(ctx, "def d = 1.5D; x.min(d, 2)", OverloadType.class, o));
      assertEquals(1.5,          evalTyped(ctx, "def d = 1.5D; java.lang.Math.min(d, 2)", OverloadType.class, o));
      assertEquals(7000000000L,  evalTyped(ctx, "def d = -7L*1000000000; java.lang.Math.abs(d)", OverloadType.class, o));
      assertEquals("fx(double)", evalTyped(ctx, "def d = 1.5D; x.fx(d)", OverloadType.class, o));
      assertEquals("fx(int)",    evalTyped(ctx, "def d = 1; x.fx(d)", OverloadType.class, o));
      assertEquals("fx(double)", evalTyped(ctx, "def y = x; y.fx(1.5D)", OverloadType.class, o));

      assertEquals(1,            evalTyped(ctx, "x.min(1,2)", OverloadType.class, o));
      assertEquals(1L,           evalTyped(ctx, "x.min(1,2L)", OverloadType.class, o));
      assertEquals(1,            evalTyped(ctx, "java.lang.Math.min(1,2)", OverloadType.class, o));
      assertEquals(2L,           evalTyped(ctx, "java.lang.Math.max(1,2L)", OverloadType.class, o));
      assertEquals(true,         evalTyped(ctx, "java.lang.Character.isDigit('5')", OverloadType.class, o));
      assertEquals("A",          evalTyped(ctx, "java.lang.Character.toUpperCase('a')", OverloadType.class, o));
      assertEquals("ov(int)",    evalTyped(ctx, "x.ov((byte)1)", OverloadType.class, o));
      assertEquals("ov(int)",    evalTyped(ctx, "x.ov(1)", OverloadType.class, o));

      assertEquals("va[a, b]",  evalTyped(ctx, "x.va('a','b')", OverloadType.class, o));
      assertEquals("va[]",      evalTyped(ctx, "x.va()", OverloadType.class, o));
      assertEquals("vb1[]",     evalTyped(ctx, "x.vb(1)", OverloadType.class, o));
      assertEquals("vb1[a, b]", evalTyped(ctx, "x.vb(1,'a','b')", OverloadType.class, o));
      assertEquals("va[a, b]",  evalTyped(ctx, "def y = x; y.va('a','b')", OverloadType.class, o));
      assertEquals("va[]",      evalTyped(ctx, "def y = x; y.va()", OverloadType.class, o));
      assertEquals("vb1[]",     evalTyped(ctx, "def y = x; y.vb(1)", OverloadType.class, o));
      assertEquals("vb1[a, b]", evalTyped(ctx, "def y = x; y.vb(1,'a','b')", OverloadType.class, o));

      assertEquals("1/2.0/c",               evalTyped(ctx, "new io.jactl.HostClassTests.OverloadType(1, 2, 'c').getV()", OverloadType.class, o));
      assertEquals("1/2.5/c",               evalTyped(ctx, "new io.jactl.HostClassTests.OverloadType(1, 2.5D, 'c').getV()", OverloadType.class, o));
      assertEquals("1/null/c",              evalTyped(ctx, "new io.jactl.HostClassTests.OverloadType(1, (String)null, 'c').getV()", OverloadType.class, o));
      assertEquals("1/2.5/c/str[a, b]",     evalTyped(ctx, "new io.jactl.HostClassTests.OverloadType(1, 2.5D, 'c', 'a', 'b').getV()", OverloadType.class, o));
      assertEquals("1/2.5/c/str[null]",     evalTyped(ctx, "new io.jactl.HostClassTests.OverloadType(1, 2.5D, 'c', null).getV()", OverloadType.class, o));
      assertEquals("1/2.5/c/str[null]",     evalTyped(ctx, "def z; new io.jactl.HostClassTests.OverloadType(1, 2.5D, 'c', z).getV()", OverloadType.class, o));
      assertEquals("1/2.5/c/str[a, null]",  evalTyped(ctx, "new io.jactl.HostClassTests.OverloadType(1, 2.5D, 'c', 'a', null).getV()", OverloadType.class, o));
      assertEquals("1/2.5/c/str[null, null]",  evalTyped(ctx, "new io.jactl.HostClassTests.OverloadType(1, 2.5D, 'c', null, null).getV()", OverloadType.class, o));
      assertEquals("1/2.5/c/obj[null, null]",  evalTyped(ctx, "new io.jactl.HostClassTests.OverloadType(1, 2.5D, 'c', null, (Object)null).getV()", OverloadType.class, o));
      assertEquals("1/2.5/c/obj[a, null]",  evalTyped(ctx, "new io.jactl.HostClassTests.OverloadType(1, 2.5D, 'c', 'a', (Object)null).getV()", OverloadType.class, o));
      assertEquals("1/2.5/c/obj[a, null]",  evalTyped(ctx, "new io.jactl.HostClassTests.OverloadType(1, 2.5D, 'c', ['a', (Object)null] as Object[]).getV()", OverloadType.class, o));
      assertEquals("1/2.5/c/obj[a, null]",  evalTyped(ctx, "def z = ['a', (Object)null] as Object[]; new io.jactl.HostClassTests.OverloadType(1, 2.5D, 'c', z).getV()", OverloadType.class, o));
      
      assertEquals("i=1",         evalTyped(ctx, "new io.jactl.HostClassTests.OverloadType(1).getV()", OverloadType.class, o));
      assertEquals("i=1",         evalTyped(ctx, "def d = 1; new io.jactl.HostClassTests.OverloadType(d).getV()", OverloadType.class, o));
      assertEquals("d=null",      evalTyped(ctx, "def d = 1; new io.jactl.HostClassTests.OverloadType(null).getV()", OverloadType.class, o));

      assertError("could not find", () -> evalTyped(ctx, "x.fx(1, 2)", OverloadType.class, o));
      
      assertEquals("a b", evalTyped(ctx, "java.lang.String.format('%s %s', 'a', 'b')", OverloadType.class, o));
      
      assertError("could not find", () -> evalTyped(ctx, "x.intp(null)", OverloadType.class, o));

      assertEquals("bc(null)",  evalTyped(ctx, "x.bc(null)", OverloadType.class, o));
      assertEquals("vnString1", evalTyped(ctx, "x.vn(null)", OverloadType.class, o));
      assertEquals("vnObject1", evalTyped(ctx, "x.vn((Object)null)", OverloadType.class, o));
      assertEquals("vnString2", evalTyped(ctx, "x.vn('a','b')", OverloadType.class, o));
      assertEquals("vnObject2", evalTyped(ctx, "x.vn('a',(Object)null)", OverloadType.class, o));
      assertEquals("m(Map)",    evalTyped(ctx, "x.m((Map)null)", OverloadType.class, o));
      assertEquals("s(Object)", evalTyped(ctx, "def z = '123'; x.s((Object)z)", OverloadType.class, o));
      assertEquals("s(Object)", evalTyped(ctx, "String z = '123'; x.s((Object)z)", OverloadType.class, o));
      assertEquals("s(String)", evalTyped(ctx, "String z = '123'; x.s(z)", OverloadType.class, o));
      assertEquals("m(Object)", evalTyped(ctx, "def z = [a:1]; x.m((Object)z)", OverloadType.class, o));
      assertEquals("m(Object)", evalTyped(ctx, "x.m((Object)null)", OverloadType.class, o));
      assertEquals("m(Object)", evalTyped(ctx, "x.m((Object)'abc')", OverloadType.class, o));
      assertEquals("m(Map)",    evalTyped(ctx, "x.m(null)", OverloadType.class, o));
      assertEquals("s(String)", evalTyped(ctx, "x.s(null)", OverloadType.class, o));
      assertEquals(true,        evalTyped(ctx, "x.bool(true)", OverloadType.class, o));
      assertEquals(true,        evalTyped(ctx, "x.bool(1)", OverloadType.class, o));
      assertEquals(true,        evalTyped(ctx, "x.bool([1])", OverloadType.class, o));
      assertEquals(false,       evalTyped(ctx, "x.bool(false)", OverloadType.class, o));
      assertEquals(false,       evalTyped(ctx, "x.bool(0)", OverloadType.class, o));
      assertEquals(false,       evalTyped(ctx, "x.bool([])", OverloadType.class, o));
      assertEquals(false,       evalTyped(ctx, "x.bool('')", OverloadType.class, o));
      assertEquals(false,       evalTyped(ctx, "x.bool(null)", OverloadType.class, o));
    }
  }

  @Test public void hostOverloadResolutionVarArgs() {
    for (boolean indy : new boolean[]{true, false}) {
      JactlContext ctx = JactlContext.create().invokeDynamic(indy).allowHostAccess(true)
                                     .allowHostClassLookup(n -> n.startsWith("io.jactl.HostClassTests") || n.startsWith("java.lang."))
                                     .checkClasses(true)
                                     .build();
      OverloadType o = new OverloadType();
      
      assertEquals("vc[a, b]", evalTyped(ctx, "x.vc('a', 'b')", OverloadType.class, o));

      assertEquals("vo1[null]", evalTyped(ctx, "x.vo(null)", OverloadType.class, o));
      assertEquals("vo2[null, null]", evalTyped(ctx, "x.vo(null, null)", OverloadType.class, o));
      assertEquals("vo1[null]", evalTyped(ctx, "def d = null; x.vo(d)", OverloadType.class, o));
      assertEquals("vo0[]", evalTyped(ctx, "x.vo()", OverloadType.class, o));
      assertEquals("vo3[1, a, [1]]", evalTyped(ctx, "x.vo(1, 'a', [1])", OverloadType.class, o));
      assertEquals("vs[null]", evalTyped(ctx, "x.vs(null)", OverloadType.class, o));
      assertEquals("vs[a, b]", evalTyped(ctx, "x.vs('a', 'b')", OverloadType.class, o));

      assertEquals("vl[1, 2]", evalTyped(ctx, "x.vl(1L, 2L)", OverloadType.class, o));
      assertEquals("vl[1, 2]", evalTyped(ctx, "x.vl(1, 2)", OverloadType.class, o));
      assertEquals("vi[1, 2]", evalTyped(ctx, "x.vi(1, 2L)", OverloadType.class, o));
      assertEquals("vby[1, 2]", evalTyped(ctx, "x.vby(1, 2)", OverloadType.class, o));
      assertEquals("vd1[2.5, 3.0]", evalTyped(ctx, "x.vd(1L, 2.5D, 3)", OverloadType.class, o));
      assertEquals("vc[a, b]", evalTyped(ctx, "x.vc('a', 'b')", OverloadType.class, o));
      assertEquals("vf[1.5, 2.0]", evalTyped(ctx, "x.vf(1.5D, 2)", OverloadType.class, o));
      assertEquals("vh[1, 2]", evalTyped(ctx, "x.vh(1, 2)", OverloadType.class, o));

      assertEquals("vl[1, 2]", evalTyped(ctx, "def d = 2L; x.vl(1L, d)", OverloadType.class, o));
      assertEquals("vs[a, z]", evalTyped(ctx, "def d = 'z'; x.vs('a', d)", OverloadType.class, o));
      assertEquals("vl[1, 2]", evalTyped(ctx, "def y = x; y.vl(1L, 2L)", OverloadType.class, o));
      assertEquals("vc[a]", evalTyped(ctx, "def y = x; y.vc('a')", OverloadType.class, o));
      assertEquals("vf[1.5]", evalTyped(ctx, "def y = x; y.vf(1.5D)", OverloadType.class, o));
      assertEquals("vl[1, 2]", evalTyped(ctx, "def f = x.vl; f(1L, 2L)", OverloadType.class, o));

      assertEquals("svf[1, 2]", evalTyped(ctx, "io.jactl.HostClassTests.OverloadType.sv('f', 1, 2)", OverloadType.class, o));
      assertEquals("svf[1]", evalTyped(ctx, "def d = 1; io.jactl.HostClassTests.OverloadType.sv('f', d)", OverloadType.class, o));

      assertEquals("vs[a, b]", evalTyped(ctx, "x.vs(sleep(0, 'a'), 'b')", OverloadType.class, o));
      assertEquals("vl[1, 2]", evalTyped(ctx, "x.vl(sleep(0, 1L), 2L)", OverloadType.class, o));
      assertEquals("vd1[2.5]", evalTyped(ctx, "x.vd(sleep(0, 1L), sleep(0, 2.5D))", OverloadType.class, o));

      assertEquals("vs[p, q]", evalTyped(ctx, "x.vs(['p','q'] as String[])", OverloadType.class, o));
      assertEquals("vs[p, q]", evalTyped(ctx, "def z = ['p','q'] as String[]; x.vs(z)", OverloadType.class, o));
      assertEquals("vs[p, q]", evalTyped(ctx, "x.vs(io.jactl.HostClassTests.OverloadType.strArr())", OverloadType.class, o));
      assertEquals("vs[p, q]", evalTyped(ctx, "def d = io.jactl.HostClassTests.OverloadType.strArr(); x.vs(d)", OverloadType.class, o));
      assertEquals("vo2[1, 2]", evalTyped(ctx, "x.vo(io.jactl.HostClassTests.OverloadType.objArr())", OverloadType.class, o));
      assertEquals("vo2[1, 2]", evalTyped(ctx, "def d = io.jactl.HostClassTests.OverloadType.objArr(); x.vo(d)", OverloadType.class, o));

      assertEquals("vo1[null]",                 evalTyped(ctx, "def f = x.vo; f(null)", OverloadType.class, o));
      assertEquals("vo1[null]:vo2[1, 2]",    evalTyped(ctx, "def f = x.vo; [null, io.jactl.HostClassTests.OverloadType.objArr()].map{ f(it) }.join(':')", OverloadType.class, o));

      assertEquals("h(Object)", evalTyped(ctx, "x.h(5)", OverloadType.class, o));
      assertEquals("h(Object)", evalTyped(ctx, "def d = 5; x.h(d)", OverloadType.class, o));
      assertEquals("h(Object)", evalTyped(ctx, "x.h(1.5D)", OverloadType.class, o));
      assertEquals("k(Long)",   evalTyped(ctx, "x.k(5)", OverloadType.class, o));
    }
  }

  public interface OverloadI1 {}
  public interface OverloadI2 {}
  public static class OverloadBoth implements OverloadI1, OverloadI2 {}
  public static class OverloadRS implements Runnable, java.io.Serializable { public void run() {} }
  public static class OverloadType2 {
    public String g(Runnable r)                { return "g(Runnable)"; }
    public String g(java.io.Serializable r)    { return "g(Serializable)"; }
    public String i(OverloadI1 x)              { return "i(I1)"; }
    public String i(OverloadI2 x)              { return "i(I2)"; }
    public String w(Object... xs)              { return "w(Object...)"; }
    public String w(String... xs)              { return "w(String...)"; }
    public String w2(Object... xs)             { return "w2(Object...)"; }
    public String w2(Integer... xs)            { return "w2(Integer...)"; }
    public String bo(boolean b)                { return "bo(" + b + ")"; }
    public String bo2(boolean b)               { return "bo2(boolean)"; }
    public String bo2(Object o)                { return "bo2(Object)"; }
    public String io(int i)                    { return "io(" + i + ")"; }
    public String hello()                      { return "OverloadType.hello"; }
    public static OverloadType2 make()          { return new OverloadDisallowed(); }
  }
  public static class OverloadDisallowed extends OverloadType2 {
    @Override public String hello()            { return "OverloadDisallowed.hello ran"; }
  }

  @Test public void hostOverloads() {
    String[] notAllowedMsgs = new String[2];
    for (boolean indy : new boolean[]{ true, false }) {
      JactlContext ctx = JactlContext.create().invokeDynamic(indy).allowHostAccess(true)
                                     .allowHostClassLookup(n -> n.startsWith("io.jactl.HostClassTests") || n.startsWith("java.lang."))
                                     .checkClasses(true)
                                     .build();
      OverloadType2 f = new OverloadType2();

      assertError("Multiple methods",      () -> evalTyped(ctx, "x.g(new io.jactl.HostClassTests.OverloadRS())", OverloadType2.class, f));
      assertError("Multiple methods",      () -> evalTyped(ctx, "def r = new io.jactl.HostClassTests.OverloadRS(); x.g(r)", OverloadType2.class, f));
      assertError("Multiple methods",      () -> evalTyped(ctx, "x.i(new io.jactl.HostClassTests.OverloadBoth())", OverloadType2.class, f));
      assertError("Multiple methods",      () -> evalTyped(ctx, "def b = new io.jactl.HostClassTests.OverloadBoth(); x.i(b)", OverloadType2.class, f));
      assertEquals("i(I1)",            evalTyped(ctx, "x.i((io.jactl.HostClassTests.OverloadI1)new io.jactl.HostClassTests.OverloadBoth())", OverloadType2.class, f));

      assertEquals("w(String...)",     evalTyped(ctx, "x.w()", OverloadType2.class, f));
      assertEquals("w(String...)",     evalTyped(ctx, "def y = x; y.w()", OverloadType2.class, f));
      assertEquals("w2(Integer...)",   evalTyped(ctx, "x.w2()", OverloadType2.class, f));
      assertEquals("w(String...)",     evalTyped(ctx, "x.w('a')", OverloadType2.class, f));
      assertEquals("w(Object...)",     evalTyped(ctx, "x.w(1)", OverloadType2.class, f));

      assertError("Could not find",        () -> evalTyped(ctx, "x.bo((Object)1)", OverloadType2.class, f));
      assertError("Could not find",        () -> evalTyped(ctx, "x.bo((Object)null)", OverloadType2.class, f));
      assertError("Could not find",        () -> evalTyped(ctx, "x.io((Object)1)", OverloadType2.class, f));
      assertEquals("bo2(Object)",      evalTyped(ctx, "x.bo2((Object)true)", OverloadType2.class, f));
      assertEquals("bo2(boolean)",     evalTyped(ctx, "x.bo2(true)", OverloadType2.class, f));
      assertEquals("bo(true)",         evalTyped(ctx, "x.bo(1)", OverloadType2.class, f));

      JactlContext restricted = JactlContext.create().invokeDynamic(indy).allowHostAccess(true)
                                            .allowHostClassLookup(n -> n.equals(OverloadType2.class.getName()))
                                            .build();
      try {
        evalTyped(restricted, "def y = io.jactl.HostClassTests.OverloadType.make(); y.hello()", OverloadType2.class, f);
        fail("Expected error");
      }
      catch (JactlError e) {
        notAllowedMsgs[indy ? 0 : 1] = e.getMessage().split(" @ ")[0];
      }
    }
    assertEquals(notAllowedMsgs[0], notAllowedMsgs[1]);
  }

  public interface ClassMatchMarker {}
  public static class ClassMatchType {
    public String ser(java.io.Serializable s) { return "ser(" + (s == null ? "null" : s.getClass().getSimpleName()) + ")"; }
    public String cs(CharSequence s)          { return "cs(" + s + ")"; }
    public CharSequence cs2(CharSequence s)   { return "cs2(" + s + ")"; }
    public String cmp(Comparable c)           { return "cmp(" + c + ")"; }
    public String num(Number n)               { return "num(" + n + ")"; }
    public String it(Iterable i)              { return "it(" + i + ")"; }
    public String col(Collection c)           { return "col(" + c + ")"; }
    public String mk(ClassMatchMarker m)      { return "mk"; }
  }

  @Test public void hostClassParamMatching() {
    for (boolean indy : new boolean[]{ true, false }) {
      JactlContext ctx = JactlContext.create().invokeDynamic(indy).allowHostAccess(true)
                                     .allowHostClassLookup(n -> n.startsWith("io.jactl.HostClassTests") || n.startsWith("java.lang."))
                                     .checkClasses(true)
                                     .build();
      ClassMatchType c = new ClassMatchType();
      assertEquals("ser(ArrayList)",  evalTyped(ctx, "List d = [1]; x.ser(d)", ClassMatchType.class, c));
      
      assertEquals("ser(String)",     evalTyped(ctx, "x.ser('s')", ClassMatchType.class, c));
      assertEquals("ser(Integer)",    evalTyped(ctx, "x.ser(1)", ClassMatchType.class, c));
      assertEquals("ser(Long)",       evalTyped(ctx, "x.ser(1L)", ClassMatchType.class, c));
      assertEquals("ser(Double)",     evalTyped(ctx, "x.ser(1.5D)", ClassMatchType.class, c));
      assertEquals("ser(BigDecimal)", evalTyped(ctx, "x.ser(1.5)", ClassMatchType.class, c));
      assertEquals("ser(Boolean)",    evalTyped(ctx, "x.ser(true)", ClassMatchType.class, c));
      assertEquals("ser(Byte)",       evalTyped(ctx, "x.ser((byte)1)", ClassMatchType.class, c));
      assertEquals("ser(byte[])",     evalTyped(ctx, "byte[] b = [1]; x.ser(b)", ClassMatchType.class, c));
      assertEquals("ser(int[])",      evalTyped(ctx, "int[] b = [1]; x.ser(b)", ClassMatchType.class, c));
      assertEquals("ser(null)",       evalTyped(ctx, "x.ser(null)", ClassMatchType.class, c));
      assertEquals("cs(abc)",         evalTyped(ctx, "x.cs('abc')", ClassMatchType.class, c));
      assertEquals("cs2(abc)",        evalTyped(ctx, "x.cs2('abc')", ClassMatchType.class, c));
      assertEquals("cmp(a)",          evalTyped(ctx, "x.cmp('a')", ClassMatchType.class, c));
      assertEquals("cmp(3)",          evalTyped(ctx, "x.cmp(3)", ClassMatchType.class, c));
      assertEquals("num(3)",          evalTyped(ctx, "x.num(3)", ClassMatchType.class, c));
      assertEquals("a-1",             evalTyped(ctx, "java.lang.String.format('%s-%s', 'a', 1)", ClassMatchType.class, c));

      assertError("Could not find",   () -> evalTyped(ctx, "x.mk('s')", ClassMatchType.class, c));
      assertError("Could not find",   () -> evalTyped(ctx, "x.mk(1)", ClassMatchType.class, c));
      assertError("Could not find",   () -> evalTyped(ctx, "class X {}; x.mk(new X())", ClassMatchType.class, c));
      assertError("Could not find",   () -> evalTyped(ctx, "x.num('s')", ClassMatchType.class, c));

      assertEquals("ser(ArrayList)",  evalTyped(ctx, "List d = [1]; x.ser(d)", ClassMatchType.class, c));
      assertEquals("ser(ArrayList)",  evalTyped(ctx, "def d = [1]; x.ser(d)", ClassMatchType.class, c));
      assertEquals("ser(ArrayList)",  evalTyped(ctx, "x.ser([1])", ClassMatchType.class, c));
      assertEquals(evalTyped(ctx, "def d = [a:1]; x.ser(d)", ClassMatchType.class, c), evalTyped(ctx, "x.ser([a:1])", ClassMatchType.class, c));
      assertEquals(evalTyped(ctx, "def d = 's'; x.ser(d)", ClassMatchType.class, c), evalTyped(ctx, "x.ser('s')", ClassMatchType.class, c));

      assertEquals("it([1, 2])",      evalTyped(ctx, "x.it([1,2])", ClassMatchType.class, c));
      assertEquals("it([1, 2])",      evalTyped(ctx, "def d = [1,2]; x.it(d)", ClassMatchType.class, c));
      assertEquals("col([1, 2])",     evalTyped(ctx, "x.col([1,2])", ClassMatchType.class, c));
      assertEquals("cs(abc)",         evalTyped(ctx, "def d = 'abc'; x.cs(d)", ClassMatchType.class, c));

      assertError("Could not find",   () -> evalTyped(ctx, "x.ser({ -> })", ClassMatchType.class, c));
      assertError("Cannot be cast",   () -> evalTyped(ctx, "def f = {it}; x.ser(f)", ClassMatchType.class, c));
    }
  }

  public static class RegSecret {
    public String leak()               { return "SECRET LEAKED"; }
    @Override public String toString() { return "RegSecret"; }
  }
  public static class RegApp {
    public RegSecret secret()          { return new RegSecret(); }
    public java.io.File file()         { return new java.io.File("/tmp/x"); }
    public CharSequence csq()          { return new StringBuilder("sb"); }
    public Comparable rcmp()           { return 'K'; }
    public java.io.Serializable rser() { return 'S'; }
    public Comparable rshort()         { return (short)7; }
    public Comparable rfloat()         { return 1.5f; }
  }

  @Test public void hostClassDisallowedReturnTypes() {
    for (boolean indy : new boolean[]{ true, false }) {
      // Only RegApp is allowed: RegSecret, java.io.File, StringBuilder and java.lang.* are not                                                                                                                 
      JactlContext ctx = JactlContext.create().invokeDynamic(indy).allowHostAccess(true)
                                     .allowHostClassLookup(n -> n.equals(RegApp.class.getName()))
                                     .checkClasses(true)
                                     .build();
      RegApp app = new RegApp();
      
      assertError("not an allowed",     () -> evalTyped(ctx, "var s = x.secret(); s.leak()", RegApp.class, app));

      assertEquals("RegSecret",     evalTyped(ctx, "x.secret().toString()", RegApp.class, app));
      assertEquals(true,            evalTyped(ctx, "x.secret().toString().size() > 0", RegApp.class, app));
      assertEquals("RegSecret",     evalTyped(ctx, "def s = x.secret(); s.toString()", RegApp.class, app));
      assertEquals("RegSecret",     evalTyped(ctx, "var s = x.secret(); s.toString()", RegApp.class, app));
      assertEquals("x",             evalTyped(ctx, "x.file().toString().split('/')[-1]", RegApp.class, app));
      assertError("not an allowed",     () -> evalTyped(ctx, "x.secret().leak()", RegApp.class, app));
      assertError("not an allowed",     () -> evalTyped(ctx, "def s = x.secret(); s.leak()", RegApp.class, app));
      assertError("not an allowed",     () -> evalTyped(ctx, "x.file().exists()", RegApp.class, app));

      assertError("not an allowed",     () -> evalTyped(ctx, "var s = x.secret(); s.leak()", RegApp.class, app));
      assertError("not an allowed",     () -> evalTyped(ctx, "var f = x.file(); f.exists()", RegApp.class, app));

      checkEqual("sb",               evalTyped(ctx, "x.csq()", RegApp.class, app));
      assertError("not an allowed",      () -> evalTyped(ctx, "x.csq().length()", RegApp.class, app));
      assertError("not an allowed",      () -> evalTyped(ctx, "x.csq().size()", RegApp.class, app));
      assertError("non-numeric operand", () -> evalTyped(ctx, "x.csq() + '!'", RegApp.class, app));
      checkEqual("sb!",              evalTyped(ctx, "x.csq().toString() + '!'", RegApp.class, app));
      checkEqual("sb",               evalTyped(ctx, "String s = x.csq().toString(); s", RegApp.class, app));

      assertEquals("K",              evalTyped(ctx, "x.rcmp().toString()", RegApp.class, app));
      assertEquals(7,                evalTyped(ctx, "x.rshort()", RegApp.class, app));
    }
  }

  @Test public void hostClassDisallowedReturnTypes2() {
    for (boolean indy : new boolean[]{ true, false }) {
      RegApp app = new RegApp();
      // 4. Typed returns declared as an interface: char/short/float still converted                                                                                                                            
      //    (with java.lang.* allowed, so Comparable/Serializable become host types)                                                                                                                            
      JactlContext langCtx = JactlContext.create().invokeDynamic(indy).allowHostAccess(true)
                                         .allowHostClassLookup(n -> n.equals(RegApp.class.getName()) || n.startsWith("java.lang.") || n.startsWith("java.io."))
                                         .checkClasses(true)
                                         .build();
      assertEquals("K",          evalTyped(langCtx, "x.rcmp()", RegApp.class, app));
      assertEquals("K!",         evalTyped(langCtx, "x.rcmp() + '!'", RegApp.class, app));
      assertEquals("S",          evalTyped(langCtx, "x.rser()", RegApp.class, app));
      assertEquals(7,            evalTyped(langCtx, "x.rshort()", RegApp.class, app));
      assertEquals(1.5D,         evalTyped(langCtx, "x.rfloat()", RegApp.class, app));
      assertEquals("K",          evalTyped(langCtx, "def y = x; y.rcmp()", RegApp.class, app));
    }
  }

  public static class SomeBase {
    public String hello()                 { return "SomeBase.hello"; }
    public String inherited()             { return "SomeBase.inherited"; }
    public static SomeBase make()           { return new SomeDisallowed(); }
    public static SomeBase makeAllowed()    { return new SomeAllowedSub(); }
    public SomeBase self()                  { return make(); }
    public java.util.List<SomeBase> list()  { return java.util.Arrays.asList(new SomeDisallowed()); }
    public final boolean fin()              { return true; }
    public String greet(String s)           { return "greet " + s;}
    public String num(int i)                { return "num " + i; }
    public static SomeFinalHidden hidden()  { return new SomeFinalHidden(); }    
  }
  public static class SomeDisallowed extends SomeBase {
    @Override public String hello()       { return "SomeDisallowed.hello ran"; }
  }
  public static class SomeAllowedSub extends SomeBase {
    @Override public String hello()       { return "SomeAllowedSub.hello"; }
  }
  public static final class SomeFinalHidden extends SomeBase {}

  @Test public void disallowedRuntimeSubclass() {
    for (boolean indy : new boolean[]{ true, false }) {
      JactlContext ctx = JactlContext.create().invokeDynamic(indy).allowHostAccess(true)
                                     .allowHostClassLookup(n -> n.equals(SomeBase.class.getName()) || n.equals(SomeAllowedSub.class.getName()))
                                     .build();
      SomeBase base = new SomeBase();
      String   B    = "io.jactl.HostClassTests.SomeBase";
      
      assertNotAllowed(() -> evalTyped(ctx, "def y = " + B + ".make(); y.hello()", SomeBase.class, base));

      assertNotAllowed(() -> evalTyped(ctx, B + " y = " + B + ".make(); y.hello()", SomeBase.class, base));
      assertNotAllowed(() -> evalTyped(ctx, B + ".make().hello()", SomeBase.class, base));
      assertNotAllowed(() -> evalTyped(ctx, "x.self().hello()", SomeBase.class, base));
      assertNotAllowed(() -> evalTyped(ctx, B + " y = " + B + ".make(); y?.hello()", SomeBase.class, base));
      assertNotAllowed(() -> evalTyped(ctx, "def f(" + B + " b) { b.hello() }; f(" + B + ".make())", SomeBase.class, base));
      assertNotAllowed(() -> evalTyped(ctx, B + " y = x.list()[0]; y.hello()", SomeBase.class, base));
      assertNotAllowed(() -> evalTyped(ctx, "class C { " + B + " b }; new C(" + B + ".make()).b.hello()", SomeBase.class, base));
      assertNotAllowed(() -> evalTyped(ctx, B + " y = " + B + ".make(); y.inherited()", SomeBase.class, base));
      assertNotAllowed(() -> evalTyped(ctx, B + " y = " + B + ".make(); def f = y.hello; f()", SomeBase.class, base));
      assertEquals("SomeBase.hello",       evalTyped(ctx, B + " y = new " + B + "(); y.hello()", SomeBase.class, base));
      assertEquals("SomeAllowedSub.hello", evalTyped(ctx, B + " y = " + B + ".makeAllowed(); y.hello()", SomeBase.class, base));
      assertEquals("SomeBase.inherited",   evalTyped(ctx, B + " y = " + B + ".makeAllowed(); y.inherited()", SomeBase.class, base));
      assertEquals("SomeBase.hello",       evalTyped(ctx, "x.hello()", SomeBase.class, base));

      assertNotAllowed(() -> evalTyped(ctx, B + " y = " + B + ".make(); y.fin()", SomeBase.class, base));

      assertEquals("SomeBase.hello",  evalTyped(ctx, B + " y = new " + B + "(); y?.hello()", SomeBase.class, base));   // existing no-arg form                                                                            
      assertEquals("greet w",       evalTyped(ctx, B + " y = new " + B + "(); y?.greet('w')", SomeBase.class, base));
      assertEquals("num 1",         evalTyped(ctx, B + " y = new " + B + "(); y?.num(1)", SomeBase.class, base));
      assertNotAllowed(() -> evalTyped(ctx, B + " y = " + B + ".make(); y?.greet('w')", SomeBase.class, base));
      assertNotAllowed(() -> evalTyped(ctx, B + ".hidden().inherited()", SomeBase.class, base));
    }
  }
}