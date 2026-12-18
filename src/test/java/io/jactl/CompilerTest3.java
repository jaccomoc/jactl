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

import io.jactl.compiler.Compiler;
import io.jactl.runtime.NullError;
import io.jactl.runtime.RuntimeError;
import io.jactl.runtime.TimeoutError;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;

public class CompilerTest3 extends BaseTest {
  @Test
  public void die() {
    testError("die \"ab${2+3}\"", "ab5");
    testError("die if true", "die if true");
    testError("die if true", "script death");
    testError("die", "script death");
    testError("die", "die");
  }

  @Test
  public void eval() {
    test("eval('1',[:])", 1);
    test("eval('1')", 1);
    test("eval('x',[x:null])", null);
    test("eval('x + (byte)1',[x:(byte)3])", (byte) 4);
    test("eval('x + 1',[x:3])", 4);
    test("eval('x + 1L',[x:3])", 4L);
    test("eval('x + 1',[x:3L])", 4L);
    test("eval('x + 1',[x:'3'])", "31");
    test("eval('x + 1',[x:3]) + eval('x+3',[x:3])", 10);
    test("eval('x x + 1',[x:3])", null);
    test("def vars = [x:3]; eval('x x + 1',vars); vars.'$error' =~ /unexpected token/i", true);
    test("def vars = [output:null]; eval('''def x = 'abc'; output = x.size()''',vars); vars.output", 3);
    test("eval('''result = 0; for(int i = 0; i < 5; i++) result += i; result''',[result:null])", 10);
    test("['[1,2]','[3]'].map{ eval(it,[:]) }", Utils.listOf(Utils.listOf(1, 2), Utils.listOf(3)));
    test("['[1,2]','[3]'].map{ sleep(0,it) }.map{ eval(it,[:]) }", Utils.listOf(Utils.listOf(1, 2), Utils.listOf(3)));
    test("eval('x + y', [x:1,y:2]); def m = [y:2]; eval('x + y', m); m.'$error' =~ /reference to missing variable 'x'/i", true);
    test("eval(null)", null);
    testError("eval(123, [:])", "eval expects a string");
    test("def code = null; def v = [:]; eval(code, v)", null);
    test("def v = [:]; eval(null, v)", null);
    test("def code = null; eval(code)", null);
  }

  @Test
  public void evalWithTimeout() {
    JactlContext context = getJactlContext(true, false, false, 2000, 10);
    JactlScript  script  = Jactl.compileScript("eval('10.each{ sleep(20) }')", new HashMap(), context);
    assertThrows(TimeoutError.class, () -> script.eval(new HashMap<>()));
    assertThrows(TimeoutError.class, () -> script.eval(new HashMap<>()));
    JactlScript script2 = Jactl.compileScript("eval('def f = true ? sleep : null; 10.each{ f(20) }')", new HashMap(), context);
    assertThrows(TimeoutError.class, () -> script2.eval(new HashMap<>()));
    assertThrows(TimeoutError.class, () -> script2.eval(new HashMap<>()));
  }

  @Test
  public void evalWithLoopLimit() {
    JactlContext context = getJactlContext(true, false, false, 1000, 10000);
    JactlScript  script  = Jactl.compileScript("eval('int i; for (i=0; i<2000; i++) { }; i')", new HashMap(), context);
    assertThrows(TimeoutError.class, () -> script.eval(new HashMap<>()));
    assertThrows(TimeoutError.class, () -> script.eval(new HashMap<>()));
  }

  @Test
  public void evalWithAsync() {
    test("eval('sleep(0,1)')", 1);
    test("eval('sleep(0,1)+sleep(0,2)')+eval('sleep(0,3)+sleep(0,4)')", 10);
    test("eval('''['[1,2]','[3]'].map{ sleep(0,it) }.map{ eval(it,[:]) }''')", Utils.listOf(Utils.listOf(1, 2), Utils.listOf(3)));
    test("eval('''result = 0; for(int i = 0; i < 5; i++) result += sleep(0,i-1)+sleep(0,1); result''',[result:null])", 10);
    test("eval('''eval('sleep(0,1)+sleep(0,2)')+eval('sleep(0,3)+sleep(0,4)')''')", 10);
  }

  @Test
  public void evalTimeoutSyncMode() {
    isAsync = false;
    JactlContext context = getJactlContext(true, false, false, 2000, 10);
    JactlScript  script  = Jactl.compileScript("eval('10.each{ sleep(20) }')", new HashMap(), context);
    assertThrows(TimeoutError.class, () -> script.eval(new HashMap<>()));
    assertThrows(TimeoutError.class, () -> script.eval(new HashMap<>()));
    JactlScript script2 = Jactl.compileScript("eval('def f = true ? sleep : null; 10.each{ f(20) }')", new HashMap(), context);
    assertThrows(TimeoutError.class, () -> script2.eval(new HashMap<>()));
    assertThrows(TimeoutError.class, () -> script2.eval(new HashMap<>()));
  }

  @Test
  public void timeoutSyncMode() {
    isAsync = false;
    JactlContext context = getJactlContext(true, false, false, 2000, 10);
    JactlScript  script  = Jactl.compileScript("10.each{ sleep(20) }", new HashMap(), context);
    assertThrows(TimeoutError.class, () -> script.eval(new HashMap<>()));
    assertThrows(TimeoutError.class, () -> script.eval(new HashMap<>()));
    JactlScript script2 = Jactl.compileScript("def f = true ? sleep : null; 10.each{ f(20) }", new HashMap(), context);
    assertThrows(TimeoutError.class, () -> script2.eval(new HashMap<>()));
    assertThrows(TimeoutError.class, () -> script2.eval(new HashMap<>()));
  }

  @Test public void questionDotSquare() {
    test("int[] a = [1]; boolean t = false; def y = do { if (t) { a?[0] } else { 3000000000L } }; y", 3000000000L);
    test("int[] a = [1]; boolean t = false; def y = do { if (t) { a?[0] } else { 2.5D } }; y", 2.5D);
    test("class X { int i = 1 }; X x = new X(); boolean t = false; def y = do { if (t) { x?.i } else { 3000000000L } }; y", 3000000000L);
    test("def f(List l, boolean t) { def y = do { if (t) { l?.size() } else { 3000000000L } }; y }; f([1], false)", 3000000000L);
    test("def f(List l, boolean t) { def y = do { if (t) { l?.size() } else { 3000000000L } }; y }; f(null, true)", null);
    useAsyncDecorator = false;
    test("def f(List l, boolean t) { def y = do { if (t) { l?.size() } else { 3000000000L } }; y }; f([1,2], true)", 2L);
  }
  
  @Test public void questionDotSwitch() {
    test("class X { int i = 1 }; X x = new X(); switch (x?.i) { int j -> j + 1; default -> 'null' }", 2);
    test("class X { int i = 1 }; X x = null; switch (x?.i) { int j -> j + 1; default -> 'null' }", "null");
    test("def f(List l) { switch (l?.size()) { 1 -> 10; 2 -> 20; default -> 'none' } }; f([1,2])", 20);
    test("def f(List l) { switch (l?.size()) { 2 -> it * 10; default -> 'none' } }; f([1,2])", 20);
    test("def f(List l) { switch (l?.size()) { int n -> n * 10; default -> 'none' } }; f([1,2])", 20);
    test("def f(List l) { switch (l?.size()) { int n -> n * 10; default -> 'none' } }; f(null)", "none");
    test("def f(List l) { switch (l?.size()) { 1 -> 'a'; 2 -> 'b'; 3 -> 'c'; default -> 'n' } }; f([1])", "a");
    test("def f(List l) { switch (l?.size()) { 1 -> 'a'; 2 -> 'b'; 3 -> 'c'; default -> 'n' } }; f(null)", "n");
    test("class X { int i = 1 }; def f(X x) { switch (x?.i) { 1 -> 'a'; 2 -> 'b'; 3 -> 'c'; default -> 'n' } }; f(new X())", "a");
    test("int[] a = [5]; switch (a?[0]) { int j -> j; default -> 'none' }", 5);
    test("class X { long l = 3 }; X x = new X(); switch (x?.l) { long v -> v * 2; default -> 'none' }", 6L);
    test("class X { long l = 3 }; X x = new X(); switch (x?.l) { long v if v == 3 -> v * 2; default -> 'none' }", 6L);
    test("class X { long l = 3 }; X x = null; switch (x?.l) { long v -> v * 2; default -> 'none' }", "none");
    test("class X { long l = 3 }; X x = null; switch (x?.l) { long v if v == 3 -> v * 2; default -> 'none' }", "none");
    test("def f(List l) { switch (l?.size()) { 2 -> 'two'; default -> 'other' } }; f(null)", "other");
    test("class X { int i = 1 }; X x = null; switch (x?.i) { 1 -> 'one'; null -> 'null'; default -> 'other' }", "null");
  }

  @Test public void questionFieldAccess() {
    useAsyncDecorator = false;
    String P = "def t = []; def m = [a:1]; def p() { t <<= 'parent'; m }; def k() { t <<= 'key'; 'a' }; def v() { t <<= 'value'; 5 }; def nv() { t <<= 'value'; null }; def np() { t <<= 'parent'; null }; ";
    test(P + "p()[k()] = v(); t",   Utils.listOf("value", "parent", "key"));
    test(P + "p().(k()) = v(); t",   Utils.listOf("value", "parent", "key"));
    test(P + "p()[k()] ?= v(); t",  Utils.listOf("value", "parent", "key"));
    test(P + "p().(k()) ?= v(); t",  Utils.listOf("value", "parent", "key"));
    test(P + "p()[k()] ?= nv(); t", Utils.listOf("value"));
    test(P + "p().(k()) ?= nv(); t", Utils.listOf("value"));
    test(P + "p()[k()] += v(); t",  Utils.listOf("parent", "key", "value"));
    test(P + "p().(k()) += v(); t",  Utils.listOf("parent", "key", "value"));
    test(P + "np()?[k()]; t", Utils.listOf("parent"));
    test(P + "np()?.(k()); t", Utils.listOf("parent"));
    test(P + "np()?[k()] ?= v(); t", Utils.listOf("value", "parent"));
    test(P + "np()?.(k()) ?= v(); t", Utils.listOf("value", "parent"));
    test(P + "np()?[k()] = v(); t",  Utils.listOf("value", "parent"));
    test(P + "np()?.(k()) = v(); t",  Utils.listOf("value", "parent"));
    test(P + "np()?[k()] += v(); t", Utils.listOf("parent"));
    test(P + "np()?.(k()) += v(); t", Utils.listOf("parent"));
    test(P + "def r = (np()?[k()] = v()); r", null);
    test(P + "def r = (np()?.(k()) = v()); r", null);
    test("int[] a = [10,20]; int i = 0; a[i++] = i; a",  new int[]{0, 20});
    test("int[] a = [10,20]; int i = 0; a[i++] += i; a", new int[]{11, 20});
    testError("int[] a = null; a[0] ?= 7", "null value");
    test("int[] a = null; a?[0] ?= 7", null);
    test("int[] a = null; a?[0] ?= 7; a", null);
    test("String[] a = ['10','20']; String i = '0'; a[(i += '1').size() - 2] = i; a",  new String[]{"0", "20"});
    testError("String[] a = null; a[0] ?= '7'", "null value");
    test("String[] a = null; a?[0] ?= '7'", null);
    test("String[] a = null; a?[0] ?= '7'; a", null);
    test("class X { int i }; X x = null; x?.i = 5; x", null);
    test("class X { int i }; X x = null; x?.i ?= 5; x", null);
    test("class Y { int j = 0 }; class X { Y y; int i = 0 }; X x; x?.y?.j = 5; x", null);
    testError("class Y { int j = 0 }; class X { Y y; int i = 0 }; X x; x?.y.j = 5; x", "null value");
    test("class Y { int j = 0 }; class X { Y y = null; int i = 0 }; X x; x.y.j = 5; x.toString()", "[y:[j:5], i:0]");
    test("class Y { int j = 0 }; class X { Y y = null; int i = 7 }; X x; x.y.j = 5; x.toString()", "[y:[j:5], i:7]");
    testError("class Y { int j = 0 }; class X { Y y; int i = 0 }; X x; x.y.j = 5; x.toString()", "null value");
    test("class Z { int k = 0 }; class Y { Z z = null; int j = 0 }; class X { Y y = null; int i = 0 }; X x; x.y.z.k = 5; x.toString()", "[y:[z:[k:5], j:0], i:0]");
    test("class Z { int k = 0 }; class Y { Z z = null; int j = 0 }; class X { Y y = null; int i = 0 }; X x = new X(); x.y.z.k = 5; x.toString()", "[y:[z:[k:5], j:0], i:0]");
    test("class Y { int j = 0 }; class X { Y y; int i = 0 }; X x; x?.y?.j ?= 5; x", null);
    test("int i = 0; def s; s?[i++]; i", 0);
    test("int i = 0; def s; s?[i++] += 1; i", 0);
    test("String[] a = ['10','20']; String i = '8'; a[(i += '9').size() - 2] += i; a", new String[]{"1089", "20"});
    test("def f(int[] a) { a?[0] + 1 }; f([1])", 2);
    testError("def f(int[] a) { a?[0] + 1 }; f(null)", "null value");
    test("class X { int i = 0 }; X x = new X(); [1, x?.i ?= 3]", Utils.listOf(1,3));
    test("class X { int i = 0 }; X x = null; [1, x?.i ?= 3]", Utils.listOf(1,null));
    test("class X { int i = 0 }; def f(X x) { x?.i ?= 3 }; X x = new X(); f(x)", 3);
    test("class X { int i = 0 }; def f(X x) { x?.i ?= 3 }; X x = new X(); f(x); x.toString()", "[i:3]");
    test("class X { int i = 0 }; def f(X x) { x?.i ?= 3 }; X x = new X(); f(null)", null);
    test("def x = [:]; x.a?.b = 5; x.toString()", "[:]");
    test("Map x = [:]; x.a?.b = 5; x.toString()", "[:]");
    test("def x = [:]; x.a?.b = 5; x", Utils.mapOf());
    test("def x = [:]; x.a.b?.c = 5; x", Utils.mapOf("a", Utils.mapOf()));
    test("def x = [a:[:]]; x.a?.b = 5; x", Utils.mapOf("a", Utils.mapOf("b", 5)));
    testError("class Y { int j = 0 }; class X { Y y = null }; X x; x?.y.j = 5", "null value for parent");
    test("class Y { int j = 0 }; class X { Y y = null }; X x = new X(); x?.y.j = 5; x.y.j", 5);
    testError("def x; x?.a.b = 5", "null");
    testError("class Y { int j = 0 }; class X { Y y; int i = 0 }; X x; x?.y.j = 5; x", "null value for parent");
    test("class Y { int j = 0 }; class X { Y y; int i = 0 }; X x = new X(y:null); x?.y.j = 5; x.y.j", 5);
    testError("class Z { int j = 0 }; class Y { Z z = null }; class X { Y y = null }; X x; x?.y.z.j = 5", "null");
    test("class Z { int j = 0 }; class Y { Z z = null }; class X { Y y = null }; X x = new X(); x?.y.z.j = 5; x.y.z.j", 5);
    testError("class Z { int j = 0 }; class Y { Z z = null }; class X { Y y = null }; X x; x?.y?.z.j = 5; x", "null value for parent");
    testError("class Y { int j = 0 }; class X { Y y; int i = 0 }; X x; x.y.j = 5", "type X has mandatory field(s) y");
    testError("class Y { int j }; class X { Y y = null }; X x = new X(); x.y.j = 5", "type Y has mandatory field(s) j");
    testError("class Y { int j = 0 }; class X { Y y; int i = 0 }; X x; x?.y.j = 5", "null value for parent accessing field j");
    test("class X { int k = 2; Y y = null }; class Y { int j = 1 }; X x; x.y.j = 5; x.k", 2);
    test("class X { int k = 2 }; X x; x.k = 5; x.k", 5);
    test("def x = null; def y = [:]; (x ?: y).a = 2; [x,y].toString()", "[null, [a:2]]");
    testError("class X { Y y }; class Y { Z z }; class Z { int i = 3 }; X x = new X(null); x.y.z.i = 4", "type Y has mandatory field(s) z");
    test("class X{ int i = 3 }; X x = null; (x?:new X()).i = 4; x", null);
    test("def x = null; def y = [:]; (x ?: y).a = 4; [x, y]", Utils.listOf(null, Utils.mapOf("a", 4)));
    testError("class X { Y y }; class Y { Z z }; class Z { int i = 3 }; X x = new X(null); x.y.z.i = 4", "mandatory field(s) z");
    testError("class Y { int j }; class X { Y y = null }; X x = new X(); x.y.j += 5", "mandatory field(s) j");
    testError("class Y { int j }; class X { Y y = null }; def x = new X(); x.y.j = 5", "mandatory field(s) j");
  }
  
  @Test public void questionDotMethod() {
    Runnable tests = () -> {
      test("def x = null; var v = x?.i; def f() { v }; f(); v", null);
      test("class X { int i }; X x = null; var v = x?.i; def f() { v }; f(); v", null);
      test("class X { int i }; X x = null; var v = x?.i; def f() { v }; f(); v", null);
      test("class X { int i = 3 }; X x = new X(); var v = x?.i; def f() { v }; f(); v", 3);
      testError("def x = null; var v = x?.i; def f() { v++ }; f(); v", "null value");
      testError("class X { int i }; X x = null; var v = x?.i; def f() { v++ }; f(); v", "null value");
      testError("class X { int i = 3 }; X x = null; var v = x?.i; def f() { v++ }; f(); v", "null value");
      test("class X { int i = 3 }; X x = new X(); var v = x?.i; def f() { v++ }; f(); v", 4);
      testError("def x = null; x.size()", "null value");
      test("def x = null; x?.size()", null);
      testError("List x = null; x.size()", "null object");
      test("List x = null; x?.size()", null);
      test("List x = null; var v = x?.size()", null);
      testError("List x = null; int n = x?.size(); n", "cannot convert null");
      testError("List x = null; long n = x?.size(); n", "cannot convert null");
      test("List x = null; def n = x?.size(); n", null);
      testError("List x = null; x?.size() + 1", "null value");
      testError("List x = null; -(x?.size())", "null value");
      test("List x = null; x?.map()", null);
      test("List x = null; x?.map{ it }", null);
      test("List x = null; x?.map{ sleep(0,it) }", null);
      test("List x = null; x?.map{ sleep(0,it) }?.size()", null);
      test("List x = null; x?.map()?.size()", null);
      test("List x = [1,2,3]; x?.size()", 3);
      test("Map x = null; x?.size()", null);
      test("String x = null; x?.size()", null);
      testError("class X { List x = null; List f() { x } }; X x = null; x?.f()?.toChar()", "no such method 'toChar'");
      test("class X { List x = null; List f() { x } }; def x = null; x?.f()?.size()", null);
      test("class X { List x = null; List f() { x } }; def x = null; [1, x?.f()]", Utils.listOf(1, null));
      test("class X { List x = null; List f() { sleep(0,x) } }; def x = null; [1, x?.f()]", Utils.listOf(1, null));
      test("class X { List x = null; List f() { x } }; def x = null; [1, x?.f()?.size()]", Utils.listOf(1, null));
      test("class X { List x = null; List f() { x } }; def x = null; [1, x?.f()?.map{ sleep(0,it) }]", Utils.listOf(1, null));
      test("class X { List x = null; List f() { x } }; X x = null; [1, x?.f()]", Utils.listOf(1, null));
      test("class X { List x = null; List f() { sleep(0,x) } }; X x = null; [1, x?.f()]", Utils.listOf(1, null));
      test("class X { List x = null; List f() { x } }; X x = null; [1, x?.f()?.size()]", Utils.listOf(1, null));
      test("class X { List x = null; List f() { x } }; X x = null; [1, x?.f()?.map{ sleep(0,it) }]", Utils.listOf(1, null));
      test("class X { List x = null; List f(i) { x } }; int i = 0; X x = null; x?.f(i++)?.size()", null);
      test("class X { List x = null; List f(i) { x } }; int i = 0; X x = null; x?.f(i++)?.size(); i", 0);
      test("class X { List x = null; int f() { 3 } }; def x = null; x?.f()", null);
      test("class X { int f(a, b = [1]) { a } }; X x = new X(); int n = x.f(5) + 1", 6);
      test("class X { int f(a, b = [1]) { a } }; X x = new X(); x?.f(5)", 5);
      test("class X { int f(a, b = [1]) { a } }; X x = new X(); int n = x?.f(5); n + 1", 6);
      test("class X { def f(a, b = 2) { a } }; X x = null; x?.f(1)", null);
      test("class X { def f(a, b = [1]) { a } }; X x = null; x?.f(1)", null);
      test("List x = null; int i = 0; x?.max(i++ ? {} : {}); i", 0);
      test("List x = null; int i = 0; x?.max(i++ ? { sleep(0,it) } : { sleep(0,it) }); i", 0);
      test("def x = null; int i = 0; x?.max(i++ ? {} : {}); i", 0);
      test("List x = null; for (i in x?.map()) {}", null);
      test("List x = null; for (i in x?.map()) { sleep(0,i) }", null);
      test("int x = 3; x?.toString()", "3");
      test("long x = 4; x?.sqrt()", 2);
      test("4?.sqr()", 16);
      test("def f(List l) { l?.size() + 1 }; f([1,2])", 3);
      testError("def f(List l) { l?.size() + 1 }; f(null)", "null value");
      test("def f(Map m) { m?.size() + 1 }; f([a:1])", 2);
      testError("def f(Map m) { m?.size() + 1 }; f(null)", "null value");
      test("def f(List l) { String s = l?.join(','); s.size() }; f([1,2,3])", 5);
      testError("def f(List l) { String s = l?.join(','); s.size() }; f(null)", "null object");
      test("List l = [1,2]; l = [3,4,5]; l?.size() + 1", 4);
      test("class X { int f(a, b = [1]) { a } }; def g(X x) { x?.f(5) }; g(new X())", 5);
      test("class X { int f(a, b = [1]) { a } }; def g(X x) { x?.f(5) }; g(null)", null);
      test("def f(List l) { var v = l?.size(); v }; f([1,2])", 2);
      test("def f(List l) { var v = l?.size(); v }; f(null)", null);
      test("def f(List l) { l?.size()?.sqr() }; f([1,2])", 4);
      test("def f(List l) { l?.size()?.sqr() }; f(null)", null);
      test("def f(List l) { def r = []; for (x in [l?.size()]) { r <<= x }; r }; f([4])", Utils.listOf(1));
      test("def f(List l) { def r = []; for (x in [l?.size()]) { r <<= x }; r }; f(null)", Utils.listOf((Object) null));
      test("def f(List l) { l?.size() ?: 3000000000L }; f(null)", 3000000000L);
      test("int[] a = [1]; boolean t = false; def y = do { if (t) { a?[0] } else { 3000000000L } }; y", 3000000000L);
      test("int[] a = [1]; boolean t = false; def y = do { if (t) { a?[0] } else { 2.5D } }; y", 2.5D);
      test("class X { int i = 1 }; X x = new X(); boolean t = false; def y = do { if (t) { x?.i } else { 3000000000L } }; y", 3000000000L);
      test("def f(List l, boolean t) { def y = do { if (t) { l?.size() } else { 3000000000L } }; y }; f([1], false)", 3000000000L);
      test("def f(List l, boolean t) { def y = do { if (t) { l?.size() } else { 3000000000L } }; y }; f(null, true)", null);
    };
    invokeDynamic = true;
    tests.run();
    invokeDynamic = false;
    tests.run();
    globalAliases = false;
    tests.run();
  }

  @Test public void asyncFunctions() {
    useAsyncDecorator = false;
    test("sleep(1,2)", 2);
    test("def f = sleep; f(1,2)", 2);
    test("sleep(timeMs:1,data:2)", 2);
    test("def f = sleep; f(timeMs:1,data:2)", 2);
    testError("def f = sleep; f(timeMs:1,datax:2)", "no such parameter");
    testError("sleep('abc')", "cannot be cast to number");
    testError("def f = sleep; f('abc')", "cannot be cast");
    test("sleep(1,(byte)2)", (byte) 2);
    test("sleep(1,2L)", 2L);
    test("sleep(1,2D)", 2D);
    test("sleep(1,2.0)", "#2.0");
    test("sleep(1,[])", Utils.listOf());
    test("sleep(1,[:])", Utils.mapOf());
    test("sleep(1,{it*it})(2)", 4);
    test("var x=1L; var y=1D; sleep(1,2)", 2);
    test("sleep(1,2) + sleep(1,3)", 5);
    test("List l=[1,2]; Map m=[a:1]; String s='asd'; int i=1; long L=1L; double d=1.0D; Decimal D=1.0; sleep(1,2) + l.size() + m.size() + i + L + d + D + sleep(1,3) + l.size() + m.size() + i + L + d + D", "#19.0");
    test("var l=[1,2]; var m=[a:1]; var s='asd'; var i=1; var L=1L; var d=1.0D; var D=1.0; sleep(1,2) + l.size() + m.size() + i + L + d + D + sleep(1,3) + l.size() + m.size() + i + L + d + D", "#19.0");
    test("def l=[1,2]; def m=[a:1]; def s='asd'; def i=1; def L=1L; def d=1.0D; def D=1.0; sleep(1,2) + l.size() + m.size() + i + L + d + D + sleep(1,3) + l.size() + m.size() + i + L + d + D", "#19.0");
    test("sleep(1,sleep(1,2))", 2);
    test("sleep(sleep(1,1),2)", 2);
    test("sleep(sleep(1,1),sleep(1,2))", 2);
    test("sleep(1,sleep(sleep(1,1),2)) + sleep(1,3)", 5);
    test("def y; y ?= sleep(1,2); y", 2);
    test("def y; y ?= sleep(1,null); y", null);
    test("def x; def y; y ?= sleep(1,x)?.size(); y", null);
    test("def x; def y; y ?= x?.(sleep(1,'si') + sleep(1,'ze'))()?.size(); y", null);
    test("def x = [1,2,3]; def y; y ?= x?.(sleep(1,'si') + sleep(1,'ze'))(); y", 3);
    test("def x = [1,2,3]; def y; y ?= x?.(sleep(sleep(1,1),'si') + sleep(sleep(1,1),'ze'))(); y", 3);
    test("def f(int x) { sleep(1,x) + sleep(1,x) }; f(1)", 2);
    test("def f(int x = sleep(1,1)) { sleep(1,x) + sleep(1,x) }; f()", 2);
    test("def f(long x = sleep(1,1)) { sleep(1,x) + sleep(1,x) }; f()", 2L);
    test("def f(double x = sleep(1,1)) { sleep(1,x) + sleep(1,x) }; f()", 2D);
    test("def f(int x = sleep(1,1) + sleep(1,2)) { sleep(1,x) + sleep(1,x) }; f()", 6);
    test("def f(int x = sleep(sleep(1,1),sleep(1,1))) { sleep(1,x) + sleep(1,x) }; f()", 2);
    test("def f(x = sleep(1,2),y=sleep(1,x*x)) { x * y }; f()", 8);
    test("def f(x = sleep(1,2),y=sleep(1,x*x)) { x * y }; f(sleep(1,3),sleep(1,5))", 15);
    test("def f(x = sleep(1,2),y=sleep(1,x*x)) { sleep(1,x) * sleep(1,y) }; f()", 8);
    test("def f(x=8) { def g = {sleep(1,it)}; g(x) }; f()", 8);
    test("def f(x = sleep(1,2),y=sleep(1,x*x)) { def g = { sleep(1,it) + sleep(1,it) }; g(x)*g(y) }; f()", 32);
    test("\"${sleep(1,2) + sleep(1,3)}\"", "5");
    test("\"${sleep(1,'a')}:2\"", "a:2");
    test("\"${sleep(1,'a')}:${sleep(1,2)}\"", "a:2");
    test("\"${sleep(1,'a')}:${sleep(1,2) + sleep(1,3)}\"", "a:5");
    test("def x = 0; for (int i=sleep(1,1),j=sleep(1,2*i),k=0; k<sleep(1,5) && i < sleep(1,100); k=sleep(1,k)+1,i=i+sleep(1,1),j=sleep(1,j+1)) { x += sleep(1,k+i+j); }; x", 45);

    test("sleep(0,2)", 2);
    test("def f() { sleep(0,1) }; f()", 1);
    test("def f = sleep; f(0,2)", 2);
    test("def f(x){sleep(0,x)}; f(sleep(0,2))", 2);
    test("def f(x){sleep(0,x)}; def g = f; g(2)", 2);
    test("def f(x){sleep(0,x)}; def g; g = f; g(2)", 2);
    test("def f(x){sleep(0,x)}; def g; g = f; 2", 2);
    test("def f(x){sleep(0,x)}; def g = f; g = {it}; g(2)", 2);
    test("def f(x){x}; def g = f; g = {it}; g(2)", 2);
    test("def g(x){sleep(0,x)*sleep(0,x)}; def f(x){g(sleep(0,x)*sleep(0,1))*sleep(0,x)}; f(2)", 8);
    test("def g = {sleep(0,it)*sleep(0,it)}; def f(x,y){g(x)*sleep(0,x)*sleep(0,y)}; f(2,1)", 8);
    test("def g; g = {it*it}; def f(x){g(x)*x}; f(2)", 8);
    test("def g = {it*it}; def h = { def f(x){g(x)*x}; f(it) }; h(2)", 8);
    test("def g = {it*it}; def h = { g(it)*it }; g = {sleep(0,it)*it}; h(2)", 8);
    test("def g = {it*it}; def h = { def f(x){g(x)*x}; f(it) }; g = {sleep(0,it)*it}; h(2)", 8);
    test("def g = {it*it}; def h = { def f(x){g(x)*x}; f(it) }; g = {it*it}; h(2)", 8);
    test("def g = {it*it}; def h = { def f(x){g(x)*x}; g={it*it}; f(it) }; h(2)", 8);
    test("{it*it*it}(2)", 8);
    test("{it*it*sleep(0,it)}(2)", 8);
    test("def f(x=sleep(0,2)){x*x}; f(3)", 9);
    test("def f(x=sleep(0,2)){x*x}; f()", 4);
    test("def f(x){g(x)*g(x)}; def g(x){sleep(0,1)+sleep(0,x-1)}; f(2)", 4);
    test("def f(x){x<=1?1:g(x)}; def g(x){ def h(x){f(x-1)+j(x)}; h(x) }; def j(x){x+x}; f(2)", 5);
    test("def f(x){x<=1?1:g(x)}; def g(x){ def h(x){f(x-1)+j(x)}; h(x) }; def j(x){sleep(0,x)+sleep(0,x)}; f(2)", 5);
    test("def f(x){x<=1?1:g(x)}; def g(x){ def h(x){f(x-1)+j(sleep(0,-23)+sleep(0,x+23))}; h(x) }; def j(x){x+x}; f(2)", 5);
    test("def f(x){x<=1?1:g(x)}; def g(x){ def h(x){f(x-1)+j(x)}; h(x) }; def j(x){f(x-1)+f(x-1)}; f(2)", 3);
    test("def f(x){x<=1?1:g(sleep(0,x-23)+sleep(0,23))}; def g(x){ def h(x){f(x-1)+j(x)}; h(x) }; def j(x){f(x-1)+f(x-1)}; f(2)", 3);
    test("def f(x){x<=1?1:g(x)}; def g(x){ def h(x){f(x-1)+j(x)+j(x)}; h(x) }; def j(x){f(sleep(0,x)-1)+f(sleep(0,x)-1)}; f(2)", 5);
    test("def f = {it}; f(2)", 2);
    test("def f = {sleep(0,it)+sleep(0,it)}; f(2)", 4);
    test("def f(x){g(x)}; def g(x){sleep(0,x)+sleep(0,x)}; f(2)+f(3)", 10);
    test("def s = sleep; def f(x){x<=1?s(0,1):g(x)}; def g(x){s(0,x)+s(0,f(x-1))}; f(2)+f(3)", 9);
    test("def f(x){x<=1?1:g(x)}; def g(x){def s = sleep; s(0,x) + s(0,f(x-1))}; f(2)+f(3)", 9);
    test("int i = 1; def f(){ return sleep(0,{ ++i }) }; def g = f(); g() + g()", 5);
    test("int i = sleep(0,-1)+sleep(0,2); def f(){ return sleep(0,{ sleep(0,++i - 1)+sleep(0,1) }) }; def g = f(); g() + g()", 5);
    test("byte i = 5; def f(byte x = sleep(0,(byte)1)+sleep(0,(byte)1), byte y=sleep(0,{x+i}())+sleep(0,{x+i+(byte)1}()), byte z=3) { sleep(0,x)+sleep(0,y)+sleep(0,z) }; f()", (byte) 20);
    test("int i = 5; def f(int x = sleep(0,1)+sleep(0,1), long y=sleep(0,{x+i}())+sleep(0,{x+i+1}()), double z=3) { sleep(0,x)+sleep(0,y)+sleep(0,z) }; f()", 20D);
    test("def x = 1; while (true) { (false and break) or x = sleep(0,2); break }; x", 2);
    test("def x = 1; true and sleep(0, x = 2); x", 2);
    test("def x = 1; true and sleep(0, x ?= 2); x", 2);
    test("int x = 1; x += sleep(0,x) + sleep(0,x); x", 3);
    test("def x = 1; x += sleep(0,x) + sleep(0,x); x", 3);
    test("def f(int x, long y, String z, double d) { sleep(0,x++); sleep(0,y++); sleep(0,d++); z = sleep(0,z) * sleep(0,x); z + \": x=$x,y=$y,d=$d\" }; f(1,2,'x',3D)", "xx: x=2,y=3,d=4.0");
    test("int x = 1; long y = 2; double d = 3; sleep(0, d = sleep(0, y = sleep(0, x += sleep(0,x=3)) + x) + y) + x", 20L);
    test("def x = 1; x ?= sleep(0, null as int); x", 1);
    test("def f = null; f = { null as int }; def x = 1; x ?= sleep(0, 1) + f(); x", 1);
    test("def f = null; f = { sleep(0,null) as int }; def x = 1; x ?= f(); x", 1);
    test("def f(x) { x == 1 ? 3 : f(sleep(0,x.a)) }; f([a:[a:[a:1]]])", 3);
    testError("def f(x) { x == 1 ? 3 : f(sleep(0,x.a)) }; f([a:[a:[a:2]]])", "invalid parent object type");
  }
  
  @Test public void asyncForwardReferences() {
    test("def c() { a() }; def a() { [1,2].map{ b(it) } }; def b(x) { sleep(0, x) }; c()", Utils.listOf(1,2));
    test("class X { static def c() { a() }; static def a() { [1,2].map{ b(it) } }; static def b(x) { sleep(0, x) } }; X.c()", Utils.listOf(1,2));
    test("def c() { a() }; def a() { def g = { b(it) }; [1,2].map(g) }; def b(x) { sleep(0, x) }; c()", Utils.listOf(1,2));
    test("def c() { a() }; def a() { def h(x) { b(x) }; [1,2].map(h) }; def b(x) { sleep(0, x) }; c()", Utils.listOf(1,2));
    test("def c() { a() }; def a() { [1,2].map{ [it].map{ b(it) }[0] } }; def b(x) { sleep(0, x) }; c()", Utils.listOf(1,2));
    test("def d() { c() }; def c() { a() }; def a() { [1,2].filter{ b(it) }.map{ it * 10 } }; def b(x) { sleep(0, x) > 1 }; d()", Utils.listOf(20));
    test("def c() { def r = a(); r.size() }; def a() { [1,2].map{ b(it) } }; def b(x) { sleep(0, x) }; c()", 2);
    test("def c() { a() }; def a() { [1,2].map{ b(it) } }; def b(x) { x * 2 }; c()", Utils.listOf(2,4));
  }

  @Test
  public void asyncFieldAccess() {
    test("Map m = [(sleep(0,'a')):sleep(0,1)]; m.\"${sleep(0,'a')}\"", 1);
    test("def m = [(sleep(0,'a')):sleep(0,1)]; m.\"${sleep(0,'a')}\"", 1);
  }

  @Test
  public void asyncErrorPropagation() {
    testError("def f(m) { m.y.z == 1 ? 1 : sleep(0,m.x) + sleep(0,f([x:m.x-1])) }; f([x:3])", "null value for parent");
    testError("def f(m) { m.x == ('x'+m.x) as Decimal ? 1 : sleep(0,m.x) + sleep(0,f([x:m.x-1])) }; f([x:3])", "string value is not a valid decimal");
  }

  @Test
  public void keywordAsIdentifier() {
    testError("int for = 3", "expecting identifier");
    testError("int for(x){x}", "expecting identifier");
  }

  @Test
  public void endOfLine() {
    test("1 + \n2", 3);
    test("def x =\n1 + \n2", 3);
    test("def x =\n1 + \n(2\n)", 3);
    test("def x =\n1 + (\n2)\n", 3);
    test("def x =\n1 + (\n2)\n", 3);
    test("[1,2,3].map{\n\nit}", Utils.listOf(1, 2, 3));
    test("['a','b'].map{\n\n\"\"\"\"$it=\" + $it\"\"\" }.\n\njoin(' + \", \" + ')", "\"a=\" + a + \", \" + \"b=\" + b");
    test("def f = {\nreturn }; f()", null);
    test("def f = {\nreturn\n}; f()", null);
    test("while (false) { 1 }\n2", 2);
    test("if (true) {\n if (true) \n1\n\n [1].map{ it }\n}\n", Utils.listOf(1));
    test("if (true) {\n if (true) {\n1\n}\n [1].map{ it }\n}\n", Utils.listOf(1));
    test("true or false\nand true", true);
    test("true \nor \nreturn", true);
    test("true \nor \nnot return", true);
    test("true or not\nreturn", true);
    test("true or not\nnot\nfalse\nand true", true);
    test("true &&\nfalse", false);
    test("true \n && \n false", false);
    test("true &&\n!\n!\n!\nfalse", true);
    test("def x=1; ++\nx", 2);
    test("def x=1; ++\n++\nx", 3);
    test("[a\n:\n1\n]", Utils.mapOf("a", 1));
    test("1\n[1].map{ it }", Utils.listOf(1));
    test("'123'[2]", "3");
    test("'123'\n[2]", Utils.listOf(2));
    test("('123'\n[2])", "3");
    test("def x=[1,2,3]; x\n[2]", Utils.listOf(2));
    test("def x=[1,2,3]; def f={it}; f(x\n[2])", 3);
    testError("def x = 1; ++\n++\nx\n++\n++;\n++\nx\nx", "unexpected token ';'");
    testError("def x = 1; ++\n++\nx++ ++", "cannot be used here");
    testError("def x = 1; ++\n++\nx\n++\n++", "unexpected end-of-file");
    test("[\n1\n,\n2\n,\n3\n]", Utils.listOf(1, 2, 3));
    test("def f(x\n,\ny\n)\n{\nx +\ny\n}\nf(1,2)", 3);
    testError("4\n/2", "unexpected end of file in string");
    test("4\n-3*2", -6);
    test("int\ni\n=\n3\n", 3);
    test("int\ni\ni\n=\n3\n", 3);
    test("int\ni\ni\n=\n3\ni", 3);
    test("int\ni =\n3\n", 3);
    test("int\ni =\n1,\nj =\n2,\nk\ni+j", 3);
    test("for\n(\nint\ni =\n4-\n3,\nj =\n4/\n2\n;\ni\n<\n10\n;\ni++\n)\n;", null);
    test("for\n(\nvar\ni =\n4-\n3,\nj =\n4/\n2\n;\ni\n<\n10\n;\ni++\n)\n;", null);
    test("for\n(\n[\nint\ni\n,\nj\n]\nin\n[\n[\n1\n,\n2\n]\n]\n)\n;\n", null);
    test("int s; for\n(\nvar\ni\nin\n[\n4\n,\n2\n])\ns\n+=\ni;s", 6);
    test("def x = [1,2]; if\n(\nx\n[\n0\n]\n)\n4", 4);
    test("def x = [1,2]; def i = 0; while\n(\nx\n[\n0\n]\n>\n10\n||\ni++\n<2\n)\nx[\n2\n]\n=\n7\nx[2]", 7);
    test("def (i\n,\nj\n)\n=\n[\n1\n,\n2\n]\ni+j\n", 3);
    test("(1 + 2) +\n 3\n", 6);
    test("(1 + 2)\n + 3\n", 3);
  }

  @Test
  public void eof() {
    testError("def ntimes(n,x) {\n for (int i = 0; i < n; i++) {\n", "unexpected end-of-file");
  }

  @Test public void globalsOptimisation() {
    globals.put("x", "abc");
    test("sleep(0,x) + sleep(0,'d')", "abcd");
    test("sleep(0,x) + sleep(0,'d') + sleep(0,x)", "abcdabc");
    globals.put("x", 123);
    test("x", 123);
    test("x + 1", 124);
    test("def f(n) { x = n }; x = 1; x + 'abc'.size() + x", 5);
    test("def f(n) { x = n }; x = 1; x + f(3) + x", 7);
    test("def f(n) { x = n }; x = 1; def y = x + f(3) + x; x = 3; y + x", 10);
    test("def f(n) { x = n }; x = 1; def y = ++x + x + f(3) + x; x = 3; y + x", 13);
    test("def f(n) { x = n }; x = 1; def y = (x += 1) + x + f(3) + x; x = 3; y += x; f(1); y + x", 14);
    test("def g(n) { x = n }; x = 1; def f = g; def y = (x += 1) + x + f(3); y += x; x = 3; y += x; f(1); y + x", 14);
    test("def g(n) { x = n }; x = 1; def f = g; def y = (x += 1) + x + f(3); y += x; x = 3; y += x; f(1); y + x", 14);
    test("def g(n) { if (false) { sleep(0) }; x = n }; x = 1; def f = g; def y = (x += 1) + x + f(3); y += x; x = 3; y += x; f(1); y + x", 14);
    test("sleep(0); x if true; sleep(0,x)", 123);
    test("def f() { def m = [:]; x ?= m.a.b() }; f()", null);
    test("def m = [:]; x ?= m.a.b()", null);
  }

  private interface InputOutputTest {
    void accept(String code, String input, Object expectedResult, String expectedOutput);
  }

  InputOutputTest replTest = (code, input, expectedResult, expectedOutput) -> {
    testCounter++;
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    doTest(Utils.listOf(), code, input, output, true, true, false, expectedResult);
    assertEquals(expectedOutput, output.toString());

    output = new ByteArrayOutputStream();
    doTest(Utils.listOf(), code, input, output, false, true, false, expectedResult);
    assertEquals(expectedOutput, output.toString());

    output = new ByteArrayOutputStream();
    doTest(Utils.listOf(), code, input, output, true, true, true, expectedResult);
    assertEquals(expectedOutput, output.toString());
  };

  @Test
  public void beginEndBlocks() {
    // Test in repl mode only so that we can use global vars
    // Auto-creation ???
    //    test.accept("x = x + 1", 1, "");
    //    test.accept("++x", 1, "");
    //    test.accept("x.a = 1", 1, "");
    //    test.accept("x.a = 1; x.a", 1, "");

    replTest.accept("BEGIN{ x = 1 }; x", null, 1, "");
    replTest.accept("BEGIN{ x = [:] }; x.a = 1", null, 1, "");
    replTest.accept("BEGIN{ x = [:] }; x.a; BEGIN { x.a = 1 }", null, 1, "");
    replTest.accept("END { print 'x' }", null, true, "x");
    replTest.accept("END { x = 7 }; x = 2; BEGIN { x = 3 }", null, 7, "");
    replTest.accept("BEGIN { def x = 7 }; x = 2; END { x + x }", null, 4, "");
    //    replTest.accept("BEGIN { def x = 7 }; x = 2; END { println 'end1'; x + x }; BEGIN{ x += 3 }; END { println 'end2'; x + x + x }", null, 6, "end1\nend2\n");
  }

  @Test
  public void nextLine() {
    replTest.accept("nextLine() == null", null, true, "");
    replTest.accept("nextLine() == 'x'", "x", true, "");
    replTest.accept("nextLine() == 'x' && nextLine() == null", "x", true, "");
    replTest.accept("while (it = nextLine()) println it", "x", null, "x\n");
    replTest.accept("while ((it = nextLine()) != null) println it", "x\ny\n\nz\n", null, "x\ny\n\nz\n");
    replTest.accept("stream(nextLine).map{ eval(it,[:]) }", "[1,2]\n[3]\n", Utils.listOf(Utils.listOf(1, 2), Utils.listOf(3)), "");
    replTest.accept("stream{sleep(0,nextLine())}.filter{ !/^$/r }.map{ eval(it,[:]) }.grouped(2).map{ it[0].size() + it[1].size() }.filter{ true }",
                    "[1,2]\n[3]\n\n", Utils.listOf(3), "");
    try {
      replTest.accept("def x = 0; while(nextLine() =~ /(\\d)/ng) { x+= $1 }; x", null, 0, "");
      fail("Expected error");
    }
    catch (AssertionError e) {
      // We expect error
    }
    replTest.accept("def x = 0; while(nextLine() =~ /(\\d)/ng) { x+= $1 }; x", "", 0, "");
    replTest.accept("def x = 0; while(nextLine() =~ /(\\d)/ng) { x+= $1 }; x", "1\n2\n3\n", 6L, "");
    replTest.accept("def x = 0; while(nextLine() =~ /(\\d)/ng) { x+= $1 }; x", "123\n666\n", 7L, "");
    replTest.accept("def x = 0; while(sleep(1,nextLine()) =~ /(\\d)/ng) { x+= $1 }; x", "123\n666\n", 7L, "");
  }

  @Test
  public void stream() {
    replTest.accept("stream{nextLine()}", "1\n4\n3\n", Utils.listOf("1", "4", "3"), "");
    replTest.accept("stream{nextLine()}.size() == 3", "1\n4\n3\n", true, "");
    replTest.accept("stream{nextLine() as int}", "1\n4\n3\n", Utils.listOf(1, 4, 3), "");
    replTest.accept("stream(nextLine).max{it as int}", "1\n4\n3\n", "4", "");
    replTest.accept("stream(closure:nextLine).max{it as int}", "1\n4\n3\n", "4", "");
    replTest.accept("def f = stream; f(nextLine).max{it as int}", "1\n4\n3\n", "4", "");
    replTest.accept("def f = stream; f(closure:nextLine).max{it as int}", "1\n4\n3\n", "4", "");
  }

  @Test
  public void groupedRepl() {
    replTest.accept("[''].map{sleep(0,it)}.filter{ !/^$/r }.map{ it.size() }.grouped(2).map{ it }.filter{ true }", "\n", Utils.listOf(), "");
  }

  @Test
  public void globalVars() {
    replError("x", "unknown variable 'x'");
    replTest.accept("x = (byte)1", "", (byte) 1, "");
    replTest.accept("x = 1", "", 1, "");
    replTest.accept("x = 1; x", "", 1, "");
    replError("x = x", "missing variable 'x'");
  }

  @Test
  public void fib() {
    final String fibDef      = "int cnt; def fib(def x) { /*cnt++;*/ x <= 2 ? 1 : fib(x-1) + fib(x-2) }";
    final String fibInt      = "int cnt; int fib(int x) { /*cnt++;*/ x <= 2 ? 1 : fib(x-1) + fib(x-2) }";
    final String fibDefSleep = "int cnt; def fib(def x) { /*cnt++;*/ x <= 2 ? 1 : sleep(0, fib(x-1)) + sleep(0, fib(x-2)) }";
    final String fibIntSleep = "int cnt; int fib(int x) { /*cnt++;*/ x <= 2 ? 1 : sleep(0, fib(x-1)) + sleep(0, fib(x-2)) }";

    BiConsumer<Integer, Object> runFibDef      = (num, expected) -> doTest(fibDef + "; def result = fib(" + num + "); //println cnt; result", expected);
    BiConsumer<Integer, Object> runFibInt      = (num, expected) -> doTest(fibInt + "; def result = fib(" + num + "); //println cnt; result", expected);
    BiConsumer<Integer, Object> runFibSleepDef = (num, expected) -> doTest(fibDef + "; def result = fib(" + num + "); //println cnt; result", expected, true);
    BiConsumer<Integer, Object> runFibSleepInt = (num, expected) -> doTest(fibInt + "; def result = fib(" + num + "); //println cnt; result", expected, true);
    //    BiConsumer<Integer,Object> runFibSleepDef = (num, expected) -> doTest(fibDefSleep + "; def result = fib(" + num + "); //println cnt; result", expected);
    //    BiConsumer<Integer,Object> runFibSleepInt = (num, expected) -> doTest(fibIntSleep + "; def result = fib(" + num + "); //println cnt; result", expected);

    //    debug=true;
    runFibDef.accept(40, 102334155);
    runFibInt.accept(40, 102334155);
    runFibDef.accept(20, 6765);
    runFibInt.accept(20, 6765);
    runFibSleepDef.accept(20, 6765);
    runFibSleepInt.accept(20, 6765);

    BiConsumer<Integer, Runnable> ntimes = (n, runnable) -> IntStream.range(0, n).forEach(i -> runnable.run());

    final int           ITERATIONS     = 0;
    Map<String, Object> globals        = new HashMap<>();
    JactlScript         scriptDef      = compile(fibDef + "; fib(40)");
    JactlScript         scriptInt      = compile(fibInt + "; fib(40)");
    JactlScript         scriptSleepDef = compile(fibDefSleep + "; fib(20)");
    JactlScript         scriptSleepInt = compile(fibIntSleep + "; fib(20)");
    ntimes.accept(ITERATIONS, () -> {
      long start = System.currentTimeMillis();
      scriptDef.eval(globals);
      System.out.println("Def Duration=" + (System.currentTimeMillis() - start) + "ms");
    });
    ntimes.accept(ITERATIONS, () -> {
      long start = System.currentTimeMillis();
      scriptInt.eval(globals);
      System.out.println("Int Duration=" + (System.currentTimeMillis() - start) + "ms");
    });
    ntimes.accept(ITERATIONS, () -> {
      long start = System.currentTimeMillis();
      scriptSleepDef.eval(globals);
      System.out.println("sleep Def Duration=" + (System.currentTimeMillis() - start) + "ms");
    });
    ntimes.accept(ITERATIONS, () -> {
      long start = System.currentTimeMillis();
      scriptSleepInt.eval(globals);
      System.out.println("sleep Int Duration=" + (System.currentTimeMillis() - start) + "ms");
    });
  }

  @Test
  public void globalsTest() {
    JactlContext jactlContext = JactlContext.create()
                                            .evaluateConstExprs(true)
                                            .classAccessToGlobals(true)
                                            .replMode(true)
                                            .debug(debugLevel)
                                            .build();

    Jactl.compileClass("class Z { int i }", jactlContext);
    Object z = Jactl.eval("new Z(2)", new HashMap(), jactlContext);

    Map<String, Object> globals = createGlobals();
    globals.put("z", z);
    globals.put("xxx", "xxx");
    BiConsumer<String, Object> runtest = (code, expected) -> {
      testCounter++;
      Object result = Compiler.eval(code, jactlContext, globals);
      assertEquals(expected, result);
    };

    runtest.accept("def i = 1; (xxx + i).size()", 4);
    runtest.accept("def x = (byte)1", (byte) 1);
    runtest.accept("def x = 1", 1);
    runtest.accept("x", 1);
    runtest.accept("def f(x){x*x}; f(2)", 4);
    runtest.accept("f(3)", 9);
    runtest.accept("z instanceof Z", true);
    runtest.accept("z.i", 2);
    runtest.accept("xxx + xxx", "xxxxxx");
    globals.put("xxx", null);
    try {
      runtest.accept("xxx + xxx", "not used");
      fail("Expected error");
    }
    catch (JactlError e) {
      assertTrue(e.getMessage().contains("Null operand for left-hand side of String concatenation"));
    }
    try {
      runtest.accept("xxx.size()", "not used");
      fail("Expected error");
    }
    catch (JactlError e) {
      assertTrue(e.getMessage().contains("null object"));
    }
    try {
      globals.put("x", null);
      runtest.accept("x + x", "not used");
      fail("Expected error");
    }
    catch (JactlError e) {
      assertTrue(e.getMessage().contains("Null operand"));
    }
    try {
      runtest.accept("Map mmm = [abc:123]; xyz", "xxx");
      fail("Expected error");
    }
    catch (CompileError e) {
      assertFalse(globals.containsKey("mmm"));
    }
    try {
      jactlContext.replMode = false;
      globals.put("abc", "string value");
      runtest.accept("def m = [abc:123]; eval('abc + abc', m)", 246);
    }
    catch (RuntimeException e) {
      fail(e.getMessage());
    }
    jactlContext.replMode = true;
  }

  @Test
  public void inifiniteLoopDetection() {
    JactlContext jactlContext2 = JactlContext.create()
                                             .maxLoopIterations(100_100_100L)
                                             .build();

    try {
      Jactl.eval("long x; def f() { for (i=0; i < 1000; i++) { x++ } }; def g() { for (i=0;i<1000;i++) { f(); x++ } }; for (i = 0; i < 100; i++) { g(); x++ }; for (i=0;i<1;i++){}; x", new HashMap(), jactlContext2);
      fail("Should have thrown");
    }
    catch (TimeoutError e) {
      assertTrue(e.getMessage().toLowerCase().contains("loop iterations limit"));
    }
    assertThrows(TimeoutError.class, () -> Jactl.eval("long x; def f() { for (i=0; i < 1000; i++) { x++ } }; def g() { for (i=0;i<1000;i++) { f(); x++ } }; for (i = 0; i < 100; i++) { g(); x++ }; for (i=0;i<1;i++){}; x", new HashMap(), jactlContext2));
    assertThrows(TimeoutError.class, () -> Jactl.eval("def f() { for (i=0; i < 100000; i++) {} }; def g() { for (i=0;i<100000;i++) { f() } }; for (i = 0; i < 100000; i++) { f() }", new HashMap(), jactlContext2));
    assertThrows(TimeoutError.class, () -> Jactl.eval("while (true) {}", new HashMap(), jactlContext2));
    assertThrows(TimeoutError.class, () -> Jactl.eval("do {} until (false)", new HashMap(), jactlContext2));
    assertThrows(TimeoutError.class, () -> Jactl.eval("while (true) { for (i = 0; i < 100000; i++) {} }", new HashMap(), jactlContext2));

    JactlContext jactlContext3 = JactlContext.create()
                                             .maxLoopIterations(1000L)
                                             .build();
    
    JactlScript script = Jactl.compileScript("while (true) { for (i = 0; i < 100000; i++) { sleep(0,0); } }",  new HashMap(), jactlContext3);
    assertThrows(TimeoutError.class, () -> script.eval(new HashMap<>()));
    JactlScript script2 = Jactl.compileScript("while (true) { for (i = 0; i < 100000; i++) { } }",  new HashMap(), jactlContext3);
    assertThrows(TimeoutError.class, () -> script2.eval(new HashMap<>()));
    
    assertThrows(TimeoutError.class, () -> Jactl.eval("while (true) { for (i = 0; i < 100000; i++) { sleep(0,0); } }", new HashMap(), jactlContext3));
    assertThrows(TimeoutError.class, () -> Jactl.eval("long x = 0; sleep(1, { while (true) { for (i = 0; i < 100; i++) { sleep(0, x++); } } }())", new HashMap(), jactlContext3));
  }

  @Test
  public void longRunningScriptTimeout() {
    JactlContext jactlContext = JactlContext.create()
                                            .maxExecutionTime(100)
                                            .build();

    JactlScript script = Jactl.compileScript("while (true) {}", new HashMap<>(), jactlContext);
    assertThrows(TimeoutError.class, () -> script.eval(new HashMap<>()));
    JactlScript script2 = Jactl.compileScript("while (true) { sleep(1) }", new HashMap<>(), jactlContext);
    assertThrows(TimeoutError.class, () -> script2.eval(new HashMap<>()));

    assertThrows(TimeoutError.class, () -> Jactl.eval("2.each{ sleep(200) }", new HashMap(), jactlContext));
    assertThrows(TimeoutError.class, () -> Jactl.eval("sleep(200)", new HashMap(), jactlContext));
    assertThrows(TimeoutError.class, () -> Jactl.eval("eval('sleep(200)')", new HashMap(), jactlContext));
    assertThrows(TimeoutError.class, () -> Jactl.eval("long x; def f() { for (i=0; i < 100000; i++) { x++ } }; def g() { for (i=0;i<10000;i++) { f(); x++ } }; for (i = 0; i < 100; i++) { g(); x++ }; for (i=0;i<1;i++){}; x", new HashMap(), jactlContext));
    assertThrows(TimeoutError.class, () -> Jactl.eval("def f() { for (i=0; i < 100000; i++) {} }; def g() { for (i=0;i<100000;i++) { f() } }; for (i = 0; i < 100000; i++) { f() }", new HashMap(), jactlContext));
    assertThrows(TimeoutError.class, () -> Jactl.eval("while (true) {}", new HashMap(), jactlContext));
    assertThrows(TimeoutError.class, () -> Jactl.eval("do {} until (false)", new HashMap(), jactlContext));
    assertThrows(TimeoutError.class, () -> Jactl.eval("while (true) { for (i = 0; i < 100000; i++) {} }", new HashMap(), jactlContext));
    assertThrows(TimeoutError.class, () -> Jactl.eval("while (true) { for (i = 0; i < 100000; i++) { sleep(0,0); } }", new HashMap(), jactlContext));
    assertThrows(TimeoutError.class, () -> Jactl.eval("long x = 0; sleep(1, { while (true) { for (i = 0; i < 100; i++) { sleep(0, x++); } } }())", new HashMap(), jactlContext));
    assertThrows(TimeoutError.class, () -> Jactl.eval("('a' * 30 + '!') =~ /^(a+)+$/", new HashMap(), jactlContext));
  }

  @Test
  public void loopAndTimeoutDetection() {
    JactlContext jactlContext = JactlContext.create()
                                            .maxExecutionTime(100)
                                            .maxLoopIterations(1000)
                                            .build();

    BiConsumer<String, String> test = (script, err) -> {
      testCounter++;
      try {
        Jactl.eval(script, new HashMap(), jactlContext);
        fail("Expected TimeoutError");
      }
      catch (TimeoutError e) {
        assertTrue(e.getMessage().contains(err));
      }
    };

    test.accept("long x; def f() { for (i=0; i < 100000; i++) { x++ } }; def g() { for (i=0;i<10000;i++) { f(); x++ } }; for (i = 0; i < 100; i++) { g(); x++ }; for (i=0;i<1;i++){}; x",
                "Loop iterations");
    test.accept("def f() { for (i=0; i < 100000; i++) {} }; def g() { for (i=0;i<100000;i++) { f() } }; for (i = 0; i < 100000; i++) { f() }",
                "Loop iterations");
    test.accept("while (true) {}", "Loop iterations");
    test.accept("do {} until (false)", "Loop iterations");
    test.accept("while (true) { for (i = 0; i < 100; i++) { sleep(2,0); } }", "exceeded max time");
    test.accept("long x = 0; sleep(1, { while (true) { for (i = 0; i < 100; i++) { sleep(2, x++); } } }())", "exceeded max time");
  }

  @Test public void iteratorLoopCounting() {
    maxIterations = 1000;
    maxExecutionTimeMs = 1000;
    limitsSet = true;
    testError("String str = 'abcdefghijklmnopqrstuvxyz' * 100; def i = 0; str.each{ i++ }; i", "loop iterations");
    testError("def str = 'abcdefghijklmnopqrstuvxyz' * 100; def i = 0; str.each{ i++ }; i", "loop iterations");
    testError("def list = [1,2,3,4,5,6,7,8,9,10]; def x = 101.flatMap{ list }; def i = 0; x.map().each{ i++ }; i", "loop iterations");
    testError("def cnt = 0; 1001.each{ cnt++ }; cnt", "loop iterations");
    testError("def list = [1,2,3,4,5,6,7,8,9,10]; def x = 101.flatMap{ list } as Object[]; def i = 0; x.map().each{ i++ }; i", "loop iterations");
  }
  
  @Test public void recursionTimeout() {
    limitsSet = true;
    maxIterations = 1000;
    testError("long fib(long x) { x <= 2 ? 1 : fib(x-1) + fib(x-2) }; fib(20)", "loop iterations");
    maxIterations = 1_000_000_000;
    maxExecutionTimeMs = 10;
    testError("long fib(long x) { x <= 2 ? 1 : fib(x-1) + fib(x-2) }; fib(50)", "execution exceeded max time");
  }
  
  @Test public void recursionStackOverflow() {
    testError("def f(x) { f(x) }; f(1)", "Stack overflow");
  }
  
  @Test
  public void disablePrint() {
    JactlContext context = JactlContext.create()
                                       .disablePrint(true)
                                       .build();

    try {
      Jactl.eval("for (i=0;i<10;i++) {\n" +
                 "  println i\n", new HashMap(), context);
      fail("Expected compile error");
    }
    catch (CompileError e) {
      assertTrue(e.getMessage().toLowerCase().contains("println has been disabled"));
    }
    Object result = Jactl.eval("def m = [x:1]; eval('print x',m); m", new HashMap(), context);
    String error  = (String) ((Map) result).get("$error");
    assertTrue(error.contains("print has been disabled"));
  }

  @Test
  public void disableDie() {
    JactlContext context = JactlContext.create()
                                       .disableDie(true)
                                       .build();

    try {
      Jactl.eval("for (i=0;i<10;i++) {\n" +
                 "  die 'error:' + \n", new HashMap(), context);
      fail("Expected compile error");
    }
    catch (CompileError e) {
      assertTrue(e.getMessage().toLowerCase().contains("die has been disabled"));
    }
    Object result = Jactl.eval("def m = [x:1]; eval('die x',m); m", new HashMap(), context);
    String error  = (String) ((Map) result).get("$error");
    assertTrue(error.contains("die has been disabled"));
  }

  @Test
  public void disableEval() {
    JactlContext context = JactlContext.create()
                                       .disableEval(true)
                                       .build();

    try {
      Jactl.eval("for (i=0;i<10;i++) {\n" +
                 "  eval('println i', [i:i])\n", new HashMap(), context);
      fail("Expected compile error");
    }
    catch (CompileError e) {
      assertTrue(e.getMessage().toLowerCase().contains("eval has been disabled"));
    }
  }

  @Test
  public void undeclaredGlobals() {
    testError("x", "unknown variable");
    allowUndeclaredGlobals = true;
    test("x", null);
    testError("class X { def f() { unknown } }; new X().f()", "unknown variable 'unknown'");
    testError(Utils.listOf("class X { def f() { unknown } }"), "new X().f()", "unknown variable 'unknown'");
    classAccessToGlobals = true;
    test("class X { def f() { unknown } }; new X().f()", null);
    JactlContext ctx    = getJactlContext(false);
    JactlScript  script = Jactl.compileScript("unknown", new HashMap(), ctx);
    assertEquals(null, script.eval(new HashMap<>()));
    assertEquals("xxx", script.eval(Utils.mapOf("unknown", "xxx")));
    assertEquals(123, script.eval(Utils.mapOf("unknown", 123)));
    Jactl.compileClass("class X { def f() { unknown } }", ctx);
    script = Jactl.compileScript("new X().f()", new HashMap<>(), ctx);
    assertEquals(null, script.eval(new HashMap<>()));
    assertEquals("xxx", script.eval(Utils.mapOf("unknown", "xxx")));
    assertEquals(123, script.eval(Utils.mapOf("unknown", 123)));
    globals.put("unknown", "abcdef");
    test(Utils.listOf("class X { def f() { unknown } }"), "new X().f()", "abcdef");
  }

  @Test
  public void invokeDynamic() {
    test("def x = 'abc'; x.length()", 3);
    test("def x = 'abc'; def result; 2.each{ result = x.length() }; result", 3);
    test("def x = 'abc'; def result; 2.each{ result = x.size() }; result", 3);
    test("def x = 'abc'; def f(a) { a.size() }; def i = f(x); x = [1,2,3,4]; 2.each{ i += f(x) }; i", 11);
    test("def x = 3; def f(byte a) { a }; def i = f(x); x = 4; 2.each{ i += f(x) }; i", (byte) 11);
    test("def x = 'abc'; x.toUpperCase()", "ABC");
    test("def list = ['1','22222','3','4444', '55555']; list.filter{ it.size() > 3 }.map{ it.toUpperCase() }.sort().join(',')", "22222,4444,55555");
    test("class X { def f(byte x) { x } }; def x = new X(); def y = 6; 2.each { x.f(y) }", null);
    test("def x=16; def f = { i=1 -> x + i }; def g = f; g()", 17);
    test("def x=16; def f = { it = x -> it }; def g = f; g()", 16);
    test("def x=16; int y = 3; long z = 6; def f = { a = x, b = y -> a + b + z }; f()", 25L);
    test("def x=16; byte y = -3; byte z = 6; def f = { a = x, b = y -> a + b + z }; f()", 16 + 256 - 3 + 6);
    test("def x=16; int y = 3; long z = 6; def f = { a = x, b = y -> a + b + z }; def g = f; g()", 25L);
    test("def x=16; int y = 3; long z = 6; def f = { a = x, b = y -> a + b + z }; def g = f; g(1)", 10L);
    test("def x=16; int y = 3; long z = 6; def f = { a = x, b = y -> a + b + z }; def g = f; g(1,4)", 11L);
    test("def f = { -> 3}; f([])", 3);
    test("def s = 'a:b:c'; s.split(/:/)", Utils.listOf("a", "b", "c"));
    test("def f(Decimal d) { d * d }; [1,2D,3.0,4L].map{ f(it) }", Utils.listOf(new BigDecimal("1"), new BigDecimal("4.00"), new BigDecimal("9.00"), new BigDecimal("16")));
    test("def f(Decimal d) { d * d }; def g = f; def result; 2.each{ result = [1,2D,3.0,4L].map{ g(it) } }; result", Utils.listOf(new BigDecimal("1"), new BigDecimal("4.00"), new BigDecimal("9.00"), new BigDecimal("16")));
    test("class X { def f(int d) { d * d } }; def x = new X(); x.f(2.1234)", 4);
    test("class X { def f(int d) { d * d } }; def x = new X(); def g = x.f; g(2.1234)", 4);
    test("class X { static def f(int d) { d * d } }; def g = X.f; g(2.1234)", 4);
    test("def i = 0; [null, 'P'].each{ i++ if sleep(0,it) }; i", 1);
    test("def b = (byte)-3; def f = { x -> x }; f(b)", (byte) -3);
    test("def b = (byte)-3; def f = { byte x -> x }; f(b)", (byte) -3);
    test("def b = (byte)-3; def f = { x -> (int)x }; f(b)", 253);
    test("def b = (byte)-3; def f = { byte x -> (int)x }; f(b)", 253);
    test("byte b = (byte)-3; def f = { x -> x }; f(b)", (byte) -3);
    test("byte b = (byte)-3; def f = { byte x -> x }; f(b)", (byte) -3);
    test("def b = (byte)-3; def f(byte x) { x }; f(b)", (byte) -3);
    test("byte b = -3; def f(byte x) { x }; f(b).toString()", "253");
    test("def f = { int a, long b, double c, int d -> a+b+c+d }; def g = f; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> g(a,b,c,d) }.sum()", 90D);
    test("def f = { a, b, c, d -> a+b+c+d }; def g = f; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> g(a,b,c,d) }.sum()", 90D);
    test("def f(int a, long b, double c, int d ) { a+b+c+d }; def g = f; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> g(a,b,c,d) }.sum()", 90D);
    test("def f(a, b, c, d) { a+b+c+d }; def g = f; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> g(a,b,c,d) }.sum()", 90D);
    test("def f(int a, long b, double c, int d ) { a+b+c+d }; def g = f; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> g(a,b,c,d) }.sum()", 90D);
    test("def f(a, b, c, d) { a+b+c+d }; def g = f; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> g(a,b,c,d) }.sum()", 90D);
    test("def f = { int a, long b, double c -> a+b+c }; def g = f; [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> g(a,b,c) }.sum()", 54D);
    test("def f = { a, b, c -> a+b+c }; def g = f; [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> g(a,b,c) }.sum()", 54D);
    test("def f(int a, long b, double c ) { a+b+c }; def g = f; [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> g(a,b,c) }.sum()", 54D);
    test("def f(a, b, c) { a+b+c }; def g = f; [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> g(a,b,c) }.sum()", 54D);
    test("def f = { int a, long b -> a+b }; def g = f; [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> g(a,b) }.sum()", 27L);
    test("def f = { a, b -> a+b }; def g = f; [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> g(a,b) }.sum()", 27D);
    test("def f(int a, long b ) { a+b }; def g = f; [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> g(a,b) }.sum()", 27L);
    test("def f(a, b) { a+b }; def g = f; [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> g(a,b) }.sum()", 27D);
    test("def f = { int a -> a }; def g = f; [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> g(a) }.sum()", 9);
    test("def f = { a -> a }; def g = f; [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> g(a) }.sum()", 9D);
    test("def f(int a ) { a }; def g = f; [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> g(a) }.sum()", 9);
    test("def f(a) { a }; def g = f; [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> g(a) }.sum()", 9D);
    test("def f(boolean a) { a ? 1D : 0 }; def g = f; [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> g(a) }.sum()", 9D);

    test("class X { def f = { int a, long b, double c, int d -> a+b+c+d }; }; def g = new X().f; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> g(a,b,c,d) }.sum()", 90D);
    test("class X { def f = { a, b, c, d -> a+b+c+d }; }; def g = new X().f; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> g(a,b,c,d) }.sum()", 90D);
    test("class X { def f(int a, long b, double c, int d ) { a+b+c+d }; }; def g = new X().f; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> g(a,b,c,d) }.sum()", 90D);
    test("class X { def f(a, b, c, d) { a+b+c+d }; }; def g = new X().f; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> g(a,b,c,d) }.sum()", 90D);
    test("class X { def f(int a, long b, double c, int d ) { a+b+c+d }; }; def g = new X().f; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> g(a,b,c,d) }.sum()", 90D);
    test("class X { def f(a, b, c, d) { a+b+c+d }; }; def g = new X().f; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> g(a,b,c,d) }.sum()", 90D);
    test("class X { def f = { int a, long b, double c -> a+b+c }; }; def g = new X().f; [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> g(a,b,c) }.sum()", 54D);
    test("class X { def f = { a, b, c -> a+b+c }; }; def g = new X().f; [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> g(a,b,c) }.sum()", 54D);
    test("class X { def f(int a, long b, double c ) { a+b+c }; }; def g = new X().f; [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> g(a,b,c) }.sum()", 54D);
    test("class X { def f(a, b, c) { a+b+c }; }; def g = new X().f; [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> g(a,b,c) }.sum()", 54D);
    test("class X { def f = { int a, long b -> a+b }; }; def g = new X().f; [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> g(a,b) }.sum()", 27L);
    test("class X { def f = { a, b -> a+b }; }; def g = new X().f; [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> g(a,b) }.sum()", 27D);
    test("class X { def f(int a, long b ) { a+b }; }; def g = new X().f; [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> g(a,b) }.sum()", 27L);
    test("class X { def f(a, b) { a+b }; }; def g = new X().f; [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> g(a,b) }.sum()", 27D);
    test("class X { def f = { int a -> a }; }; def g = new X().f; [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> g(a) }.sum()", 9);
    test("class X { def f = { a -> a }; }; def g = new X().f; [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> g(a) }.sum()", 9D);
    test("class X { def f(int a ) { a }; }; def g = new X().f; [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> g(a) }.sum()", 9);
    test("class X { def f(a) { a }; }; def g = new X().f; [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> g(a) }.sum()", 9D);
    test("class X { def f(boolean a) { a ? 1D : 0 }; }; def g = new X().f; [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> g(a) }.sum()", 9D);

    test("class X { def f = { int a, long b, double c, int d -> a+b+c+d }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D);
    test("class X { def f = { a, b, c, d -> a+b+c+d }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D);
    test("class X { def f(int a, long b, double c, int d ) { a+b+c+d }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D);
    test("class X { def f(a, b, c, d) { a+b+c+d }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D);
    test("class X { def f(int a, long b, double c, int d ) { a+b+c+d }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D);
    test("class X { def f(a, b, c, d) { a+b+c+d }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D);
    test("class X { def f = { int a, long b, double c -> a+b+c }; }; def x = new X(); [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> x.f(a,b,c) }.sum()", 54D);
    test("class X { def f = { a, b, c -> a+b+c }; }; def x = new X(); [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> x.f(a,b,c) }.sum()", 54D);
    test("class X { def f(int a, long b, double c ) { a+b+c }; }; def x = new X(); [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> x.f(a,b,c) }.sum()", 54D);
    test("class X { def f(a, b, c) { a+b+c }; }; def x = new X(); [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> x.f(a,b,c) }.sum()", 54D);
    test("class X { def f = { int a, long b -> a+b }; }; def x = new X(); [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> x.f(a,b) }.sum()", 27L);
    test("class X { def f = { a, b -> a+b }; }; def x = new X(); [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> x.f(a,b) }.sum()", 27D);
    test("class X { def f(int a, long b ) { a+b }; }; def x = new X(); [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> x.f(a,b) }.sum()", 27L);
    test("class X { def f(a, b) { a+b }; }; def x = new X(); [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> x.f(a,b) }.sum()", 27D);
    test("class X { def f = { int a -> a }; }; def x = new X(); [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> x.f(a) }.sum()", 9);
    test("class X { def f = { a -> a }; }; def x = new X(); [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> x.f(a) }.sum()", 9D);
    test("class X { def f(int a ) { a }; }; def x = new X(); [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> x.f(a) }.sum()", 9);
    test("class X { def f(a) { a }; }; def x = new X(); [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> x.f(a) }.sum()", 9D);
    test("class X { def f(boolean a) { a ? 1D : 0 }; }; def x = new X(); [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> x.f(a) }.sum()", 9D);

    test("class X { def f = { int a, long b, double c, int d, long e = 3 -> a+b+c+d+e }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D + 27);
    test("class X { def f = { a, b, c, d, e = 3 -> a+b+c+d+e }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D + 27);
    test("class X { def f(int a, long b, double c, int d, long e = 3 ) { a+b+c+d+e }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D + 27);
    test("class X { def f(a, b, c, d, e = 3) { a+b+c+d+e }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D + 27);
    test("class X { def f(int a, long b, double c, int d, long e = 3 ) { a+b+c+d+e }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D + 27);
    test("class X { def f(a, b, c, d, e = 3) { a+b+c+d+e }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D + 27);
    test("class X { def f = { int a, long b, double c, int d, long e = 2 + a -> a+b+c+d+e }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D + 27);
    test("class X { def f = { a, b, c, d, e = 2 + a -> a+b+c+d+e }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D + 27);
    test("class X { def f(int a, long b, double c, int d, long e = 2 + a ) { a+b+c+d+e }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D + 27);
    test("class X { def f(a, b, c, d, e = 2 + a) { a+b+c+d+e }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D + 27);
    test("class X { def f(int a, long b, double c, int d, long e = 2 + a ) { a+b+c+d+e }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D + 27);
    test("class X { def f(a, b, c, d, e = 2 + a) { a+b+c+d+e }; }; def x = new X(); [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> x.f(a,b,c,d) }.sum()", 90D + 27);

    test("class X { static def f(int a, long b, double c, int d ) { a+b+c+d }; }; def g = X.f; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> g(a,b,c,d) }.sum()", 90D);
    test("class X { static def f(a, b, c, d) { a+b+c+d }; }; def g = X.f; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> g(a,b,c,d) }.sum()", 90D);
    test("class X { static def f(int a, long b, double c ) { a+b+c }; }; def g = X.f; [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> g(a,b,c) }.sum()", 54D);
    test("class X { static def f(a, b, c) { a+b+c }; }; def g = X.f; [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> g(a,b,c) }.sum()", 54D);
    test("class X { static def f(int a, long b ) { a+b }; }; def g = X.f; [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> g(a,b) }.sum()", 27L);
    test("class X { static def f(a, b) { a+b }; }; def g = X.f; [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> g(a,b) }.sum()", 27D);
    test("class X { static def f(int a ) { a }; }; def g = X.f; [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> g(a) }.sum()", 9);
    test("class X { static def f(a) { a }; }; def g = X.f; [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> g(a) }.sum()", 9D);

    test("class X { static def f(int a, long b, double c, int d ) { a+b+c+d }; }; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> X.f(a,b,c,d) }.sum()", 90D);
    test("class X { static def f(a, b, c, d) { a+b+c+d }; }; [[1,2,3,4], [1L,2,3,4], [1,2L,3,4], [1,2,3L,4], [1,2,3,4L], [1L,2L,3,4], [1L,2L,3L,4], [1L,2L,3L,4L], [1D,2,3,4]].map{ a,b,c,d -> X.f(a,b,c,d) }.sum()", 90D);
    test("class X { static def f(int a, long b, double c ) { a+b+c }; }; [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> X.f(a,b,c) }.sum()", 54D);
    test("class X { static def f(a, b, c) { a+b+c }; }; [[1,2,3], [1L,2,3], [1,2L,3], [1,2,3L], [1,2,3L], [1L,2L,3], [1L,2L,3L], [1L,2L,3L], [1D,2,3]].map{ a,b,c -> X.f(a,b,c) }.sum()", 54D);
    test("class X { static def f(int a, long b ) { a+b }; }; [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> X.f(a,b) }.sum()", 27L);
    test("class X { static def f(a, b) { a+b }; }; [[1,2], [1L,2], [1,2L], [1,2], [1,2], [1L,2L], [1L,2L], [1L,2L], [1D,2]].map{ a,b -> X.f(a,b) }.sum()", 27D);
    test("class X { static def f(int a ) { a }; }; [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> X.f(a) }.sum()", 9);
    test("class X { static def f(a) { a }; }; [1, 1L, 1, 1, 1, 1L, 1L, 1L, 1D].map{ a -> X.f(a) }.sum()", 9D);
  }
  
  @Test public void invokeDynamic2() {
    test("def f(byte x) { x }; def g = f; g((byte)200) == 200", true);
    test("class X { def f(byte x) { x } }; def x = new X(); x.f((byte)200) == 200", true);
    test("class X { static def f(byte x) { x } }; def x = new X(); x.f((byte)200) == 200", true);
    test("class X { static def f(byte x) { x } }; def g = X.f; g((byte)200) == 200", true);
    JactlScript script = Jactl.compileScript("def list = [1,2,3]; list.add()", new HashMap<>());
    try {
      System.out.println("Result:" + script.eval(new HashMap<>()));
      fail("Expected error");
    }
    catch (RuntimeError e) {
    }
    try {
      System.out.println("Result:" + script.eval(new HashMap<>()));
      fail("Expected error");
    }
    catch (RuntimeError e) {
    }
    testError("def list = [1,2,3]; list.remove()", "missing mandatory argument");
    testError("def f = {x, int y -> y }; def g = f; def r = []; [2,3,[]].each{ r.add(g(1,it)) }; r", "cannot be cast to int");
    testError("def f = {x, int y -> y }; def g = f; def r = []; [2,3,null].each{ r.add(g(1,it)) }; r", "cannot convert null value to int");
    testError("def f = { x -> x }; def g = f; g(1,2,3)", "too many arguments");
    testError("def f(g) { g(1) }; def ff = f; [{it+it}, null].each{ ff(it) }", "null value for function");
    test("def f(Decimal dd) { dd }; Decimal d = null; def g = f; 2.filter{ g(d) == d }.size() == 2", true);
    testError("def f = { double dd -> dd }; Decimal d = null; def g = f; 2.filter{ g(d) == d }.size() == 2", "cannot convert null value to double");
    script = Jactl.compileScript("def f = { double dd -> dd }; Decimal d = null; def g = f; 2.filter{ g(d) == d }.size() == 2", new HashMap<>());
    for (int i = 0; i < 3; i++) {
      try {
        System.out.println("Result:" + script.eval(new HashMap<>()));
        fail("Expected error");
      }
      catch (NullError e) {
        assertTrue(e.getMessage().contains("Cannot convert null value to double"));
      }
      catch (RuntimeException e) {
        fail("Got unexpected error: " + e);
      }
    }
    test("class X { Decimal f(Decimal d = 3) { d + 1 } }; def x = new X(); x.f()", "#4");
    test("class X { Decimal f(Decimal d = 3) { d + 1 } }; def x = new X(); def g = x.f; g()", "#4");
    test("class X { def f = { Decimal d = 3 -> d + 1 } }; def x = new X(); def g = x.f; g()", "#4");
    test("def f(Decimal dd) { dd }; def g = f; def b = (byte)200; 3.map{ g(b) }.sum()", BigDecimal.valueOf(600));
  }

  @Test public void invokeDynamic3() {
    test("def f(x=4,y=5){ x + y }; def g = f; def x = 0; for (i= 0; i < 2; i++) { x += g(x:1, y:2) }; x", 6);
    test("def f(x=4,y=5){ x + y }; def g = f; def x = 0; for (i= 0; i < 2; i++) { x += g([1,2]) }; x", 6);
    test("class X { def f(x=4,y=5){ x + y } }; def g = new X().f; def x = 0; for (i= 0; i < 2; i++) { x += g([1,2]) }; x", 6);
    test("def f(byte b) { b / (byte)2 }; def g = f; def x = 0; for (i=0;i<2;i++) { x += g(200) }; x", 200);
    test("def f(byte b) { def g() { b }; g() }; f((byte)200)/2 + f((byte)200)/2", 200);
    test("def f = { byte b -> def g() { b }; g() }; f((byte)200)", (byte)200);
    test("byte b = 200; def s = 'x' * 300; def f(t, i) { t.substring(0, i).size() }; [f(s, b), f(s, b)]", Utils.listOf(200, 200));
    testError("def f(a,b) { a / b }; f(4,2); f(1,0)", "divide by zero");
    testError("def f(a,b) { a / b }; f(4.0,2.0); f(1.0,0.0)", "divide by zero");
    testError("def f(a,b) { a / b }; f(4L,2L); f(1L,0L)", "divide by zero");
    testError("def f(a,b) { a / b }; f(4L,2); f(1L,0)", "divide by zero");
    testError("def f(a,b) { a % b }; f(4,2); f(1,0)", "divide by zero");
    testError("def f(a,b) { a % b }; f(4.0,2.0); f(1.0,0.0)", "divide by zero");
    testError("def f(a,b) { a % b }; f(4L,2L); f(1L,0L)", "divide by zero");
    testError("def f(a,b) { a % b }; f(4L,2); f(1L,0)", "divide by zero");
    testError("def f(a,b) { a %% b }; f(4,2); f(1,0)", "divide by zero");
    testError("def f(a,b) { a %% b }; f(4.0,2.0); f(1.0,0.0)", "divide by zero");
    testError("def f(a,b) { a %% b }; f(4L,2L); f(1L,0L)", "divide by zero");
    testError("def f(a,b) { a %% b }; f(4L,2); f(1L,0)", "divide by zero");
    globals.put("index", null);
    testError("'abcdef'.substring(index)", "cannot convert null value to int");
    //test("eval('s.substring(n)', [s:'abcde',n:2]) == 'cde'", true);
    test("def m = [s:'abcde',n:null]; def x = []; for (i=0; i<2; i++) { eval('s.substring(n)', m); x <<= m.'$error' =~ /cannot cast null value to int/i }; x", Utils.listOf(true, true));
    test("def g = { int x -> x }; def x = []; for (int i = 0; i < 2; i++) { def m = [g:g, a:null]; eval('g(a)', m); x <<= m.'$error'.toString() =~ /Cannot cast null value to int/ }; x", Utils.listOf(true, true));
    test("class X { def f(int x) { x } }; def x = []; for (int i = 0; i < 2; i++) { def m = [x:new X(), a:null]; eval('x.f(a)', m); x <<= m.'$error'.toString() =~ /Cannot cast null value to int/ }; x", Utils.listOf(true, true));
  }
  
  @Test public void globalTypedVars() {
    globalTypedVars(Jactl.type(byte.class), (byte) 2, (byte) 3, (byte) 7);
    globalTypedVars(Jactl.type(Byte.class), (byte) 2, (byte) 3, (byte) 7);
    globalTypedVars(Jactl.BYTE_TYPE, (byte) 2, (byte) 3, (byte) 7);
    globalTypedVars(Jactl.type(Byte.class), (byte) 254, (byte) 253, (byte) -7);
    globalTypedVars(Jactl.BYTE_TYPE, (byte) 254, (byte) 253, (byte) -7);
    globalTypedVars(Jactl.type(int.class), 2, 3, 7);
    globalTypedVars(Jactl.type(Integer.class), 2, 3, 7);
    globalTypedVars(Jactl.INT_TYPE, 2, 3, 7);
    globalTypedVars(Jactl.type(long.class), 2L, 3L, 7L);
    globalTypedVars(Jactl.type(Long.class), 2L, 3L, 7L);
    globalTypedVars(Jactl.LONG_TYPE, 2L, 3L, 7L);
    globalTypedVars(Jactl.type(double.class), 2D, 3D, 7D);
    globalTypedVars(Jactl.type(Double.class), 2D, 3D, 7D);
    globalTypedVars(Jactl.DOUBLE_TYPE, 2D, 3D, 7D);
    globalTypedVars(Jactl.type(BigDecimal.class), BigDecimal.valueOf(2), BigDecimal.valueOf(3), BigDecimal.valueOf(7));
    globalTypedVars(Jactl.DECIMAL_TYPE, BigDecimal.valueOf(2), BigDecimal.valueOf(3), BigDecimal.valueOf(7));
    globalTypedVars(Jactl.type(String.class), "abc", "def", "defabcabc");
    globalTypedVars(Jactl.STRING_TYPE, "abc", "def", "defabcabc");
    globalTypedVars(Jactl.type(List.class), Utils.listOf(1, 2, 3), Utils.listOf(4, 5, 6), Utils.listOf(4, 5, 6, 1, 2, 3, 1, 2, 3));
    globalTypedVars(Jactl.LIST_TYPE, Utils.listOf(1, 2, 3), Utils.listOf(4, 5, 6), Utils.listOf(4, 5, 6, 1, 2, 3, 1, 2, 3));
    globalTypedVars(Jactl.type(Map.class), Utils.mapOf("a", 1), Utils.mapOf("b", 2, "c", 3), Utils.mapOf("a", 1, "b", 2, "c", 3));
    globalTypedVars(Jactl.MAP_TYPE, Utils.mapOf("a", 1), Utils.mapOf("b", 2, "c", 3), Utils.mapOf("a", 1, "b", 2, "c", 3));
  }

  private void globalTypedVars(JactlType type, Object x, Object y, Object expected) {
    Map<String, Object> globals = new HashMap<>();
    globals.put("x", type);
    globals.put("y", type);
    JactlContext ctx    = JactlContext.create().build();
    JactlScript  script = Jactl.compileScript("def f(){ x }; f(); y + x + f()", globals, ctx);
    try {
      script.eval(new HashMap<>());
      if (type.getJavaClass() != String.class) {
        fail("Expected error");
      }
    }
    catch (RuntimeError e) {
      assertTrue(e.getMessage().toLowerCase().contains("missing variable"));
    }
    try {
      script.eval(new HashMap() {{
        put("y", new CompilerTest3());
        put("x", new CompilerTest3());
      }});
      fail("Expected error");
    }
    catch (RuntimeError e) {
      assertTrue(e.getMessage().contains("not of type "));
    }
    assertEquals(expected, script.eval(new HashMap() {{
      put("x", x);
      put("y", y);
    }}));
  }

  @Test
  public void globalBooleanVars() {
    Map<String, Object> globals = new HashMap<>();
    globals.put("x", Jactl.type(Boolean.class));
    globals.put("y", Jactl.type(Boolean.class));
    JactlContext ctx    = JactlContext.create().build();
    JactlScript  script = Jactl.compileScript("def f(){ 1 }; f(); x && y", globals, ctx);
    try {
      script.eval(new HashMap<>());
      fail("Expected error");
    }
    catch (RuntimeError e) {
      assertTrue(e.getMessage().contains("missing variable 'x'"));
    }
    try {
      script.eval(new HashMap() {{
        put("y", new CompilerTest3());
        put("x", new CompilerTest3());
      }});
      fail("Expected error");
    }
    catch (RuntimeError e) {
      assertTrue(e.getMessage().contains("not of type Boolean"));
    }
    assertEquals(true, script.eval(new HashMap() {{
      put("x", true);
      put("y", true);
    }}));
  }

  @Test
  public void globalIntArrVars() {
    Map<String, Object> globals = new HashMap<>();
    globals.put("x", Jactl.type(int[].class));
    globals.put("y", Jactl.type(int[].class));
    JactlContext ctx    = JactlContext.create().build();
    JactlScript  script = Jactl.compileScript("def f(){ 1 }; f(); (x as List) + (y as List)", globals, ctx);
    try {
      script.eval(new HashMap<>());
      fail("Expected error");
    }
    catch (RuntimeError e) {
      assertTrue(e.getMessage().contains("missing variable 'x'"));
    }
    try {
      script.eval(new HashMap() {{
        put("y", new CompilerTest3());
        put("x", new CompilerTest3());
      }});
      fail("Expected error");
    }
    catch (RuntimeError e) {
      assertTrue(e.getMessage().contains("not of type int[]"));
    }
    assertEquals(Utils.listOf(1, 2, 3, 4, 5, 6), script.eval(new HashMap() {{
      put("x", new int[]{1, 2, 3});
      put("y", new int[]{4, 5, 6});
    }}));
  }

  @Test
  public void globalLocalDateVars() {
    Map<String, Object> globals = new HashMap<>();
    globals.put("today", Jactl.LOCAL_DATE_TYPE);
    globals.put("count", Jactl.INT_TYPE);
    JactlScript script   = Jactl.compileScript("today.plusDays(count)", globals);
    LocalDate   tomorrow = (LocalDate) script.eval(new HashMap() {{
      put("today", LocalDate.now());
      put("count", 1);
    }});
    assertEquals(LocalDate.now().plusDays(1), tomorrow);
  }

  @Test
  public void globalIntArrVar() {
    Map<String, Object> globals = new HashMap<>();
    globals.put("arr", Jactl.type(int[].class));
    JactlScript         script = Jactl.compileScript("arr.filter{ it % 2 }.sum()", globals);
    Map<String, Object> values = new HashMap<>();
    values.put("arr", new int[]{1, 2, 3, 4, 5});
    assertEquals(9, script.eval(values));
  }

  @Test
  public void globalObjectVar() {
    Map<String, Object> globals = new HashMap<>();
    globals.put("arr", Jactl.OBJECT_TYPE);
    JactlScript         script = Jactl.compileScript("arr.filter{ it % 2 }.sum()", globals);
    Map<String, Object> values = new HashMap<>();
    values.put("arr", new int[]{1, 2, 3, 4, 5});
    assertEquals(9, script.eval(values));
  }

  @Test
  public void script() {
    String source = String.join("\n",
                                "def customer = body.customer",
                                "def items    = body.items",
                                "def total    = items.map{ it.qty * it.unitPrice }.sum()",
                                "def discount = customer.tier == 'gold' && total >= 10000 ? 1500 : customer.tier == 'silver' && total >= 10000 ? 500 : 0",
                                "def subtotals = [:]",
                                "items.each{ subtotals[it.category] = (subtotals[it.category] ?: 0) + it.qty * it.unitPrice }",
                                "def result = [customer:customer.name, total:total, discount:discount, payable:total - discount, categories:subtotals, summary:\"${customer.name}: ${items.size()} items, payable ${total - discount}c\".toString()]",
                                "result");
    JactlScript script = Jactl.compileScript(source, new HashMap() {{
      put("body", new Object());
    }});
  }
  
  @Test public void stackToLocalsTests() {
    test("def y = 3; 10 + (y ? 1 : 2)", 11);
    test("def y = 3; 10 + (y ? (y ?: 1) : 2)", 13);
    test("def y = 3; [1, y ? (y ?: 1) : 2]", Utils.listOf(1, 3));
    test("def y = 3; 10 + (y ? 1 : (y ?: 2))", 11);
    test("def y = null; 10 + (y ? 1 : (y ?: 2))", 12);
    test("def y = 3; def z; 10 + (y ? (z ?= y) : 2)", 13);
    test("def y = [b:1]; 10 + (y ? (??y.a) ? 1 : 0 : 2)", 10);
    test("def y = 3; 10 + (y ? [1, (y ?: 1)][1] : 2)", 13);
    test("def y = 3; 10 + (y ? (y ? (y ?: 1) : 0) : 2)", 13);
    test("class X { def a = null }; def x = new X(); def y = 3; [1, y ? (x.a ?= y) : 2][1] == 3 && x.a == 3", true);
    test("def y = [a:1]; [y && (y.a ?: 1)]", Utils.listOf(true));
    test("def y = [a:1]; [1, y || (y.a ?: 1)]", Utils.listOf(1, true));
    test("def y = null; [1, y && (y.a ?: 1)]", Utils.listOf(1, false));
    test("def y = null; [1, y || (y?.a ?: 1)]", Utils.listOf(1, true));
    test("def y = [a:1]; 10 + ((y && (y.a ?: 1)) ? 1 : 0)", 11);
    test("def y = null; def z = 3; 10 + switch (z) { 3 -> (y ?: 1); default -> 2 }", 11);
    test("def y = null; def z = 3; [1, switch (z) { 3 -> (y ?: 1); default -> 2 }]", Utils.listOf(1, 1));
    test("def y = null; def z = 3; 10 + switch (z) { 3 -> (y ?: 1); 4 -> 4; 5 -> 5; default -> 2 }", 11);
    test("def y = null; def z = 4; 10 + switch (z) { 3 -> 3; 4 if (y ?: true) -> 2; default -> 0 }", 12);
    test("def b = true; def f(x, y) { y }; f(1, b && sleep(0, false))", false);
    test("def b = true; [1, b || sleep(0, false)]", Utils.listOf(1, true));
    test("def b = false; [1, b || sleep(0, false)]", Utils.listOf(1, false));
    test("def y = [1,2,3]; [1, y && y.map{ it * 2 }.size()]", Utils.listOf(1, true));
  }
  
  @Test public void asyncBranchMergeTests() {
    test("class X { def m(a) { a } }; class Y { def f(x) {x} }; X x = new X(); Y y = new Y(); if (true) { y.f(sleep(0,2)) } else { x.m(3) }; 'done'", "done");
    test("class X { def m(a) { a } }; def f(a) { a }; X x = new X(); if (true) { f(sleep(0,2)) } else { x.m(3) }; 'done'", "done");
    test("class X { def m(a) { a } }; def f(a) { a }; X x = new X(); def c = true; if (c) { f(sleep(0,2)) } else { x.m(3) }; 'done'", "done");
    test("class X { def m(a) { a } }; def f(a) { a }; X x = new X(); def c = true; c ? f(sleep(0,2)) : x.m(3)", 2);
    test("class X { def m(a) { a } }; def f(a) { a }; X x = new X(); def c = false; c ? f(sleep(0,2)) : x.m(3)", 3);
    test("class X { def m(a) { a } }; def f(a) { a }; X x = new X(); def c = true; def z = c ? f(sleep(0,2)) : x.m(3); z", 2);
    test("class X { def m(a) { a } }; def f(a) { a }; X x = new X(); def c = false; c ? x.m(3) : f(sleep(0,2))", 2);
    test("class X { def m(a) { a } }; def f(a) { a }; X x = new X(); def c = false; 10 + (!c ? x.m(3) : f(sleep(0,2)))", 13);
    test("class X { def m(a) { a } }; class Y { def f(a) { a }; def g(c, X x) { c ? f(sleep(0,2)) : x.m(3) } }; [new Y().g(true, new X()), new Y().g(false, new X())]", Utils.listOf(2, 3)); 
  }
  
  @Test public void reassignmentOfClosureVariables() {
    test("def f = { it }; f = { it + 1 }; f(1)", 2);
    test("def f = { it }; def g() { f = { it + 1 } }; g(); f(1)", 2);
    test("def f = { it }; def g = { f = { it + 1 } }; g(); f(1)", 2);
    test("def f = { it }; def g = { def j = { f = { it + 1 } }; j() }; g(); f(1)", 2);
    test("def f() { def f = { it }; def g = { f = { it * 10 } }; g(); f(2) }; f()", 20);
    test("def f = { it }; def g = { f = { sleep(0, it) + 1 } }; g(); f(1)", 2);
  }

  @Test public void variableReassignmentToNull() {
    test("int[] a = new int[2]; def g = { a = new int[5] }; g(); a[4] = 7; a[4]", 7);
    testError("int[] a = new int[5]; def g = { a = new int[1] }; g(); a[3]", "index out of bounds");
    testError("def f() { int[] a = new int[5]; def g() { a = new int[1] }; g(); a[3] }; f()", "index out of bounds");
    testError("String x = 'abc'; def g = { x = null }; g(); x.size()", "null object");
    test("String x = 'abc'; def g = { x += 'de' }; g(); x.size()", 5);
    testError("String x = 'abc'; x = null; for (int i = 0; i < 2; i++) { x.size() }", "null object");
    testError("String x = 'abc'; for (int i = 0; i < 2; i++) { x.size(); x = null }", "null object");
    testError("String x = 'abc'; int i = 0; while (i++ < 2) { x.size(); x = null }", "null object");
    testError("String x = 'abc'; for (i in [1,2]) { x.size(); x = null }", "null object");
    testError("def f() { String x = 'abc'; for (int i = 0; i < 2; i++) { x.size(); x = null } }; f()", "null object");
    testError("String x = 'abc'; for (int i = 0; i < 2; i++) { \"${x.size()}\"; x = null }", "null object");
    testError("class X { int a = 3 }; X x = new X(); for (int i = 0; i < 2; i++) { x.a; x = null }", "null object");
    testError("class X { def m() { 3 } }; X x = new X(); for (int i = 0; i < 2; i++) { x.m(); x = null }", "null object");
    testError("def x = 'abc'; for (int i = 0; i < 2; i++) { x.size(); x = null }", "null value");
    testError("String x = 'abc'; for (int i = 0; i < 2; i++) { def y = x; y.size(); x = null }", "null value");
    testError("List x = [1,2]; for (int i = 0; i < 2; i++) { x.map{ it * 2 }; x = null }", "null object");
    testError("String x = 'abc'; k(); x.size(); def k() { x = null }", "null object");
    test("String x = 'abc'; def r = []; for (int i = 0; i < 2; i++) { r <<= x?.size(); x = null }; r", Utils.listOf(3, null));
    test("class X { def m() { 3 } }; X x = new X(); def r = []; for (int i = 0; i < 2; i++) { r <<= x?.m(); x = null }; r", Utils.listOf(3, null));
    test("def x = 'abc'; def r = []; for (int i = 0; i < 2; i++) { r <<= x?.size(); x = null }; r", Utils.listOf(3, null));
    test("String x = 'abc'; k(); x?.size(); def k() { x = null }; x", null);
    test("class X{}; X x = new X(); def r = []; for (int i = 0; i < 2; i++) { r <<= switch (x) { X -> 1; default -> 2 }; x = null }; r", Utils.listOf(1, 2));
    test("class X{}; X x = new X(); def r = []; for (int i = 0; i < 2; i++) { r <<= switch (x) { X -> 1; def -> 2 }; x = null }; r", Utils.listOf(1, 2));
    test("class X{}; X x = new X(); k(); def k() { x = null }; switch (x) { X -> 1; default -> 2 }", 2);
  }

  @Test public void varTypeConversions() {
    test("var b = new byte[2]; b = 'ab'; \"${b as List}\"", "[97, 98]");
    test("var arr = [1,2] as int[]; arr as List", Utils.listOf(1, 2));
    test("var arr = [1,2] as int[]; def l = arr as List; l.size()", 2);
    testError("class A {}; class B {}; var y = new A(); y = new B()", "cannot cast");
    test("class A { int i = 1 }; class B extends A {}; var y = new A(); y = new B(); y.i", 1);
    test("var g = { it }; var h = g; h(3)", 3);
    test("int[] arr = [1,2] as int[]; arr as List", Utils.listOf(1, 2));
    test("byte[] b = new byte[2]; b = 'ab'; \"${b as List}\"", "[97, 98]");
    testError("class A {}; class B {}; A y = new A(); y = new B()", "cannot cast");
  }

  @Test public void forInOverClosureListLiteral() {
    test("def r = 0; for (g in [{ it + 1 }, { it * 10 }]) { r += g(1) }; r", 12);
    test("def r = []; for (g in [{ x -> x + 1 }]) { r <<= g(1) }; r", Utils.listOf(2));
    test("def r = 0; for (var g in [{ it + 1 }]) { r += g(1) }; r", 2);
    test("def fs = [{ it + 1 }]; def r = 0; for (g in fs) { r += g(1) }; r", 2);
  }

  @Test public void evalInStaticMethod() {
    test("class X { def s(x) { eval('y * 2', [y:x]) } }; new X().s(3)", 6);
    test("class X { static def s(x) { eval('y * 2', [y:x]) } }; X.s(3)", 6);
    test("class X { static def s() { eval('1 + 2') } }; X.s()", 3);
    test("class X { def s(x) { def v = [y:x,z:0]; eval('z = y * 2', v); v.z } }; new X().s(4)", 8);
    test("class X { static def s(x) { def v = [y:x,z:0]; eval('z = y * 2', v); v.z } }; X.s(4)", 8);
    test("class X { def s(x) { eval('y * 2', [y:x]) } }; new X().s(3)", 6);
  }

  @Test public void closureForwardCallClosingOverItself() {
    testError("def cc = { x -> x <= 0 ? 0 : x + dd(x-1) }; def dd(x) { x <= 0 ? 0 : cc(x) }; cc(3)", "not yet been initialised");
    test("def cc; cc = { x -> x <= 0 ? 0 : x + dd(x-1) }; def dd(x) { x <= 0 ? 0 : cc(x) }; cc(3)", 6);
  }

  @Test public void mapLiteralMissingKey() {
    testError("def m = [a:1, :2]", "unexpected token");
    testError("def m = [:2]", "unexpected token");
    testError("def m = [a:1, 2]", "unexpected token");
  }

  @Test public void opAssignNullConstant() {
    test("String s = 'ab'; s = s + null; s", "abnull");
    test("String s = 'ab'; s += 'null'; s", "abnull");
    test("String s = 'ab'; s += null; s", "abnull");
    test("def s = 'ab'; s += null; s", "abnull");
    test("def l = [1]; l += null; l", Utils.listOf(1, null));
    testError("int i = 1; i += null", "null");
    test("String s = 'ab'; s = s + null; s", "abnull");
  }

  @Test public void cliGlobalsScriptReturningNull() throws Exception {
    File globals = File.createTempFile("jactl-globals", ".jactl");
    globals.deleteOnExit();
    Files.write(globals.toPath(), "null".getBytes());
    try {
      new Jactl().run(new String[]{ "-g", globals.getPath(), "-e", "'x'" });
      fail("Expected error");
    }
    catch (RuntimeException e) {
      assertTrue(e.getMessage().toLowerCase().contains("non-map object of type: null"));
    }
  }

  @Test public void cliError() throws Exception {
    PrintStream origErr = System.err;
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    System.setErr(new PrintStream(err, true));
    try {
      new Jactl().run(new String[]{ "-e", "1/0" });
      fail("Expected error");
    }
    catch (RuntimeException e) {
      // expected
    }
    finally {
      System.setErr(origErr);
    }
    assertTrue(err.toString().toLowerCase().contains("divide by zero"));
  }

  @Test public void cliVerboseError() throws Exception {
    PrintStream origErr = System.err;
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    System.setErr(new PrintStream(err, true));
    try {
      new Jactl().run(new String[]{ "-Ee", "xyz" });
      fail("Expected error");
    }
    catch (RuntimeException e) {
      // expected
    }
    finally {
      System.setErr(origErr);
    }
    assertTrue(err.toString().toLowerCase().contains("unknown variable"));
  }
}  
