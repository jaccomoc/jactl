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

import io.jactl.runtime.*;
import org.junit.jupiter.api.Test;

import java.io.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import io.jactl.compiler.Compiler;

import static io.jactl.JactlType.ANY;
import static io.jactl.JactlType.INT;
import static org.junit.jupiter.api.Assertions.*;

public class BuiltinFunctionTests2 extends BaseTest {
  @Test public void reverse() {
    test("[].reverse()", Utils.listOf());
    test("[1].reverse()", Utils.listOf(1));
    test("1.reverse()", Utils.listOf(0));
    test("'abc'.reverse().join()", "cba");
    test("[1,2,3].reverse()", Utils.listOf(3,2,1));
    test("[1,2,3,4].reverse()", Utils.listOf(4,3,2,1));
    test("3.reverse()", Utils.listOf(2,1,0));
    test("def x = []; x.reverse()", Utils.listOf());
    test("def x = [1]; x.reverse()", Utils.listOf(1));
    test("def x = 1; x.reverse()", Utils.listOf(0));
    test("def x = 'abc'; x.reverse().join()", "cba");
    test("def x = [1,2,3]; x.reverse()", Utils.listOf(3,2,1));
    test("def x = [1,2,3,4]; x.reverse()", Utils.listOf(4,3,2,1));
    test("def x = [1,2,3,4]; x.reverse().limit(3).reverse().limit(2)", Utils.listOf(2,3));
    test("def x = [1,2,3,4]; def f = x.reverse; f()", Utils.listOf(4,3,2,1));
    test("def x = 3; x.reverse()", Utils.listOf(2,1,0));
    test("def x = 3; x.reverse().reverse().reverse()", Utils.listOf(2,1,0));
    test("[1,2,3,4].map{ sleep(0,it)+sleep(0,it) }.reverse()", Utils.listOf(8,6,4,2));
    test("[1,2,3,4].map{ sleep(0,it)+sleep(0,it) }.reverse().map{ it + 1 }", Utils.listOf(9,7,5,3));
    test("[1,2,3,4].map{ it + it }.reverse().map{ it + 1 }.sum()", 24);
    test("[1,2,3,4].map{ sleep(0,it)+sleep(0,it) }.reverse().map{ it + 1 }.sum()", 24);
    test("[1,2,3,4].map{ sleep(0,it)+sleep(0,it) }.reverse().map{ it + 1 }.limit(2).skip(-1).sum()", 7);
  }

  @Test public void collectionFlatMap() {
    test("[].flatMap()", Utils.listOf());
    test("def f = [].flatMap; f()", Utils.listOf());
    testError("[].flatMap{}{}", "too many arguments");
    testError("def x = []; x.flatMap{}{}", "too many arguments");
    test("[].flatMap{}", Utils.listOf());
    test("[1,2,3].flatMap{}", Utils.listOf());
    test("[1,2,3].flatMap()", Utils.listOf(1,2,3));
    test("['a','abc','xyz'].flatMap{ it.map{it} }", Utils.listOf("a", "a", "b", "c", "x", "y", "z"));
    test("def x = [1,2,3]; x.flatMap{}", Utils.listOf());
    test("def x = [1,2,3]; x.flatMap()", Utils.listOf(1,2,3));
    test("def x = []; x.flatMap{}", Utils.listOf());
    test("def x = []; x.flatMap()", Utils.listOf());
    test("List x = []; x.flatMap{}", Utils.listOf());
    testError("def x; x.flatMap{}", "null value");
    test("[:].flatMap{}", Utils.listOf());
    test("[:].flatMap()", Utils.listOf());
    test("[a:1,b:2,c:3].flatMap{ [it[0]+it[0],it[1]+it[1]] }", Utils.listOf("aa", 2, "bb", 4, "cc", 6));
    test("def x = [1,2,3]; def y = x.flatMap{}; y.size()", 0);
    test("var x = [1,2,3]; def y = x.flatMap{}; y.size()", 0);
    test("def x = [1,2,3]; def y = x.flatMap{[it]}; y.size()", 3);
    test("'abcde'.flatMap{it+it}.join()", "aabbccddee");
    test("def x = 'abcde'; x.flatMap{it+it}.join()", "aabbccddee");
    test("def x = 'abcde'; def f = x.flatMap; f{it+it}.join()", "aabbccddee");
    test("def x = 'abcde'; def f = x.flatMap; f{sleep(0,it)+sleep(0,it)}.join()", "aabbccddee");
    test("def x = 'abcde'; def f = x.flatMap; f(mapper:{sleep(0,it)+sleep(0,it)}).join()", "aabbccddee");
    testError("def x = 'abcde'; def f = x.flatMap; f(closurex:{sleep(0,it)+sleep(0,it)}).join()", "no such parameter");
    test("def x = 'abcde'; def f = x.flatMap(mapper:{sleep(0,it)+sleep(0,it)}).join()", "aabbccddee");
    testError("[1,2,3].flatMap{ -> }", "too many arguments");
    test("[1,[2,3,4]].flatMap()", Utils.listOf(1,2,3,4));
    test("[1,[2,3,4]].flatMap{ it instanceof List ? it : [it] }", Utils.listOf(1,2,3,4));
    test("[1,[2,[3,4],5]].flatMap()", Utils.listOf(1,2,Utils.listOf(3,4), 5));
    test("[1,[2,[3,4],5]].flatMap{ it instanceof List ? it.flatMap() : it }", Utils.listOf(1,2,3,4,5));
    test("[a:1,b:2,c:3].flatMap{ [it[0]+it[0],it[1]+it[1]] }", Utils.listOf("aa",2,"bb",4,"cc",6));
    test("[a:1,b:2,c:3].flatMap{ it[0]+it[0]+it[1]+it[1] }", Utils.listOf("aa11","bb22","cc33"));
    test("[a:1,b:2,c:3].flatMap{ it.flatMap{ it+it } }", Utils.listOf("aa",2,"bb",4,"cc",6));
    test("[a:1,b:2,c:3].flatMap(mapper:{ it.flatMap{ sleep(0,it)+sleep(0,it) } })", Utils.listOf("aa",2,"bb",4,"cc",6));
    testError("def f = [a:1,b:2,c:3].flatMap; f(closurex:{ it.flatMap{ it+it } })", "no such parameter");
    test("[a:1,b:2,c:3].flatMap{ x,y -> x + y }", Utils.listOf("a1","b2","c3"));
    test("[a:1,b:2,c:3].flatMap(mapper:{ x,y -> x + y })", Utils.listOf("a1","b2","c3"));
    test("[a:1,b:2,c:3].flatMap(mapper:{ x,y -> sleep(0,x) + sleep(0,y) })", Utils.listOf("a1","b2","c3"));
    testError("[a:1,b:2,c:3].flatMap(closurex:{ x,y -> x + y })", "no such parameter");
    testError("def f = [a:1,b:2,c:3]; f.flatMap(closurex:{ x,y -> x + y })", "no such parameter");
    test("[3,3,3,3,3].flatMap{ [it,it] }", Utils.listOf(3,3,3,3,3,3,3,3,3,3));
    test("[3,3,3,3,3].map(null).flatMap{ [it,it] }", Utils.listOf(3,3,3,3,3,3,3,3,3,3));
  }

  @Test public void mapEntryAsList() {
    test("def x; [a:1].each{ x = it }; x", Utils.listOf("a",1));
    test("def x; [a:1].each{ x = it }; x; x.size()", 2);
  }

  @Test public void reduce() {
    test("[].reduce(null){}", null);
    test("[].reduce(null){}", null);
    test("[1].reduce(null){}", null);
    testError("[1,2].reduce(0,null)", "null value");
    test("[1].reduce(0){v,e -> v + e}", 1);
    testError("[1].reduce(0)", "missing mandatory argument");
    testError("def f = [1].reduce; f(0)", "missing mandatory argument");
    test("[1,2,3].reduce(0){v,e -> v + e}", 6);
    test("[1,2,3].reduce(10){v,e -> v + e}", 16);
    test("[1,2,3].reduce([]){v,e -> v + e}", Utils.listOf(1,2,3));
    test("def f = [1,2,3].reduce; f([]){v,e -> v + e}", Utils.listOf(1,2,3));
    test("[1,2,3].reduce([]){it[0] + it[1]}", Utils.listOf(1,2,3));
    test("def f = [1,2,3].reduce; f([]){it[0] + it[1]}", Utils.listOf(1,2,3));
    test("def x = [1,2,3]; x.reduce([]){v,e -> sleep(0,v) + sleep(0,e)}", Utils.listOf(1,2,3));
    test("def x = [1,2,3]; x.reduce(initial:[],accumulator:{v,e -> sleep(0,v) + sleep(0,e)})", Utils.listOf(1,2,3));
    test("def x = [1,2,3]; def f = x.reduce; f(initial:[],accumulator:{v,e -> sleep(0,v) + sleep(0,e)})", Utils.listOf(1,2,3));
    testError("def x = [1,2,3]; def f = x.reduce; f(initialx:[],accumulator:{v,e -> sleep(0,v) + sleep(0,e)})", "missing value");
    testError("def x = [1,2,3]; def f = x.reduce; f(initial:[],x:1,accumulator:{v,e -> sleep(0,v) + sleep(0,e)})", "no such parameter");
    testError("def x = [1,2,3]; x.reduce(initial:[]){v,e -> sleep(0,v) + sleep(0,e)}", "missing value for mandatory parameter 'accumulator'");
    test("[1,2,3].reduce([]){v,e -> sleep(0,v) + sleep(0,e)}", Utils.listOf(1,2,3));
    test("def f = [1,2,3].reduce; f([]){v,e -> sleep(0,v) + sleep(0,e)}", Utils.listOf(1,2,3));
    test("[a:1,b:2].reduce(''){ it[0] + it[1] }", "['a', 1]['b', 2]");
    test("def x = [a:1,b:2]; def f = x.reduce; f(''){ v,e -> v + e }", "['a', 1]['b', 2]");
    test("'abcasfiieefaeiihsaiggaaasdh'.reduce([:]){m,c -> m[c]++; m}.sort{a,b -> b[1] <=> a[1]}.join(':')", "['a', 7]:['i', 5]:['s', 3]:['e', 3]:['f', 2]:['h', 2]:['g', 2]:['b', 1]:['c', 1]:['d', 1]");
    test("[['a',1],['b',2],['c',3]].reduce([:]){ m,it -> m[it[0]] = it[1]; m }.toString()", "[a:1, b:2, c:3]");
  }

  @Test public void skipLimit() {
    test("[1,2,3].skip(1)", Utils.listOf(2, 3));
    test("[1,2,3].skip(0)", Utils.listOf(1, 2, 3));
    test("[1,2,3].skip(3)", Utils.listOf());
    test("[1,2,3].skip(4)", Utils.listOf());
    test("[].skip(1)", Utils.listOf());
    test("[1,2,3].map{it+it}.skip(1)", Utils.listOf(4, 6));
    test("[1,2,3].map{sleep(0,it)+sleep(0,it)}.skip(1).map{it*it}", Utils.listOf(16, 36));
    test("[1,2,3].map{sleep(0,it)+sleep(0,it)}.skip(2).map{it*it}", Utils.listOf(36));
    test("'abc'.skip(2).join()", "c");
    test("[a:1,b:2,c:3].skip(1) as Map", Utils.mapOf("b", 2, "c", 3));
    test("def x = [1,2,3]; x.skip(1)", Utils.listOf(2, 3));
    test("def x = [1,2,3]; x.skip(0)", Utils.listOf(1, 2, 3));
    test("def x = [1,2,3]; x.skip(3)", Utils.listOf());
    test("def x = [1,2,3]; x.skip(4)", Utils.listOf());
    test("def x = []; x.skip(1)", Utils.listOf());
    test("def x = [1,2,3]; x.map{it+it}.skip(1)", Utils.listOf(4, 6));
    test("def x = [1,2,3]; x.map{sleep(0,it)+sleep(0,it)}.skip(1).map{it*it}", Utils.listOf(16, 36));
    test("def x = [1,2,3]; def f = x.map{sleep(0,it)+sleep(0,it)}.skip; f(1).map{it*it}", Utils.listOf(16, 36));
    test("def x = [1,2,3]; def f = x.map{sleep(0,it)+sleep(0,it)}.skip(1).map; f{it*it}", Utils.listOf(16, 36));
    test("def x = [1,2,3]; x.map{sleep(0,it)+sleep(0,it)}.skip(2).map{it*it}", Utils.listOf(36));
    test("def x = 'abc'; x.skip(2).join()", "c");
    test("def x = [a:1,b:2,c:3]; x.skip(1) as Map", Utils.mapOf("b", 2, "c", 3));
    test("def x = [a:1,b:2,c:3]; def f = x.skip; f(1) as Map", Utils.mapOf("b", 2, "c", 3));
    test("[].skip(-1)", Utils.listOf());
    test("[1,2,3].skip(-1)", Utils.listOf(3));
    test("[1,2,3].skip(-2)", Utils.listOf(2,3));
    test("[1,2,3].skip(-3)", Utils.listOf(1,2,3));
    test("[1,2,3].skip(-4)", Utils.listOf(1,2,3));
    test("[1,2,3,4,5,6].skip(-2)", Utils.listOf(5,6));
    test("[1,2,3,4,5,6].map{sleep(0,it-1)+sleep(0,1)}.filter{it%2 == 0}.skip(-2)", Utils.listOf(4,6));
    test("[1,2,3,4,5,6].map{sleep(0,it-1)+sleep(0,1)}.filter{it%2 == 0}.skip(count:-2)", Utils.listOf(4,6));
    testError("[1,2,3,4,5,6].map{sleep(0,it-1)+sleep(0,1)}.filter{it%2 == 0}.skip(countx:-2)", "no such parameter");
    testError("def f = [1,2,3,4,5,6].map{sleep(0,it-1)+sleep(0,1)}.filter{it%2 == 0}.skip; f(countx:-2)", "missing value");
    testError("def f = [1,2,3,4,5,6].map{sleep(0,it-1)+sleep(0,1)}.filter{it%2 == 0}.skip; f(count:-2, x:1)", "no such parameter");
    test("def x = []; x.skip(-1)", Utils.listOf());
    test("def x = [1,2,3]; x.skip(-1)", Utils.listOf(3));
    test("def x = [1,2,3]; x.skip(-2)", Utils.listOf(2,3));
    test("def x = [1,2,3]; x.skip(-3)", Utils.listOf(1,2,3));
    test("def x = [1,2,3]; x.skip(-4)", Utils.listOf(1,2,3));
    test("def x = [1,2,3,4,5,6]; x.skip(-2)", Utils.listOf(5,6));
    test("def x = [1,2,3,4,5,6].map{sleep(0,it-1)+sleep(0,1)}.filter{it%2 == 0}; x.skip(-2)", Utils.listOf(4,6));
    test("def x = [1,2,3,4,5,6]; def f = x.map{sleep(0,it-1)+sleep(0,1)}.filter{it%2 == 0}.skip; f(-2)", Utils.listOf(4,6));

    test("[1,2,3].limit(1)", Utils.listOf(1));
    test("[1,2,3].limit(0)", Utils.listOf());
    test("[1,2,3].limit(3)", Utils.listOf(1, 2, 3));
    test("[1,2,3].limit(4)", Utils.listOf(1, 2, 3));
    test("[1,2,3].limit(2)", Utils.listOf(1, 2));
    test("[1,2,3].limit(2).skip(1)", Utils.listOf(2));
    test("[].limit(1)", Utils.listOf());
    test("[].limit(0)", Utils.listOf());
    test("[1,2,3].map{it+it}.limit(2)", Utils.listOf(2, 4));
    test("[1,2,3].map{sleep(0,it)+sleep(0,it)}.limit(2).map{it*it}", Utils.listOf(4, 16));
    test("'abc'.limit(2).join()", "ab");
    test("[a:1,b:2,c:3].limit(2) as Map", Utils.mapOf("a", 1, "b", 2));
    test("def x = [1,2,3]; x.limit(1)", Utils.listOf(1));
    test("def x = [1,2,3]; x.limit(0)", Utils.listOf());
    test("def x = [1,2,3]; x.limit(3)", Utils.listOf(1, 2, 3));
    test("def x = [1,2,3]; x.limit(4)", Utils.listOf(1, 2, 3));
    test("def x = [1,2,3]; x.limit(2)", Utils.listOf(1, 2));
    test("def x = [1,2,3]; x.limit(2).skip(1)", Utils.listOf(2));
    test("def x = []; x.limit(1)", Utils.listOf());
    test("def x = []; x.limit(0)", Utils.listOf());
    test("def x = [1,2,3]; x.map{it+it}.limit(2)", Utils.listOf(2, 4));
    test("def x = [1,2,3]; x.map{sleep(0,it)+sleep(0,it)}.limit(2).map{it*it}", Utils.listOf(4, 16));
    test("def x = [1,2,3]; x.map{sleep(0,it)+sleep(0,it)}.limit(count:2).map{it*it}", Utils.listOf(4, 16));
    test("def x = [1,2,3]; def f = x.map{sleep(0,it)+sleep(0,it)}.limit; f(count:2).map{it*it}", Utils.listOf(4, 16));
    testError("def x = [1,2,3]; def f = x.map{sleep(0,it)+sleep(0,it)}.limit; f(countx:2).map{it*it}", "missing value");
    testError("def x = [1,2,3]; def f = x.map{sleep(0,it)+sleep(0,it)}.limit; f(count:2,x:1).map{it*it}", "no such parameter");
    test("def x = [1,2,3]; def f = x.map{sleep(0,it)+sleep(0,it)}.limit; f(2).map{it*it}", Utils.listOf(4, 16));
    test("def x = 'abc'; x.limit(2).join()", "ab");
    test("def x = [a:1,b:2,c:3]; x.limit(2) as Map", Utils.mapOf("a", 1, "b", 2));
    test("[].limit(-1)", Utils.listOf());
    test("[1,2,3].limit(-1)", Utils.listOf(1,2));
    test("[1,2,3].limit(-2)", Utils.listOf(1));
    test("[1,2,3].limit(-3)", Utils.listOf());
    test("[1,2,3].limit(-4)", Utils.listOf());
    test("[1,2,3,4,5,6].limit(-2)", Utils.listOf(1,2,3,4));
    test("[1,2,3,4,5,6].map{sleep(0,it-1)+sleep(0,1)}.filter{it%2 == 0}.limit(-2)", Utils.listOf(2));
    test("def x = []; x.limit(-1)", Utils.listOf());
    test("def x = [1,2,3]; x.limit(-1)", Utils.listOf(1,2));
    test("def x = [1,2,3]; x.limit(-2)", Utils.listOf(1));
    test("def x = [1,2,3]; x.limit(-3)", Utils.listOf());
    test("def x = [1,2,3]; x.limit(-4)", Utils.listOf());
    test("def x = [1,2,3,4,5,6]; x.limit(-2)", Utils.listOf(1,2,3,4));
    test("def x = [1,2,3,4,5,6].map{sleep(0,it-1)+sleep(0,1)}.filter{it%2 == 0}; x.limit(-2)", Utils.listOf(2));
    test("def x = [1,2,3,4,5,6]; def f = x.map{sleep(0,it-1)+sleep(0,1)}.filter{it%2 == 0}.limit; f(-2)", Utils.listOf(2));

    test("[1,2,3,4].limit(1L)", Utils.listOf(1));
    test("[1,2,3,4].limit(count:1L)", Utils.listOf(1));
    test("[1,2,3,4].limit(1.123D)", Utils.listOf(1));
    test("[1,2,3,4].limit(1.123)", Utils.listOf(1));
    testError("[1,2,3,4].limit('123')", "cannot be cast");
    testError("def f = [1,2,3,4].limit; f('123')", "cannot be cast to int");
    test("def f = [1,2,3,4].limit; f('a')", Utils.listOf(1,2,3,4));    // 'a' converted to Unicode value
    testError("[1,2,3,4].limit(count:'123')", "cannot be cast");
    testError("def f = [1,2,3,4].limit; f(count:'123')", "cannot be cast to int");
    test("def f = [1,2,3,4].limit; f(count:'a')", Utils.listOf(1,2,3,4));    // 'a' converted to Unicode value

    // Async mode fails because we wrap each method invocation with a sleep which means that the
    // map() call is forced to generate entire list before passing to limit()
    doTest("def i = 0; [1,2,3,4,5].map{ i++; it }.limit(2); i", 2);
    doTest("def i = 0; [1,2,3,4,5].map{ i++; it }.map{ sleep(0, sleep(0,it)) }.limit(2); i", 2);
    doTest("def i = 0; [1,2,3,4,5].map{ i++; it }.filter{ sleep(0,it) }.map{ sleep(0, sleep(0,it)) }.limit(2); i", 2);
  }
  
  @Test public void unique() {
    test("[].unique()", Utils.listOf());
    test("def x = []; x.unique()", Utils.listOf());
    test("[1].unique()", Utils.listOf(1));
    test("[1,1].unique()", Utils.listOf(1));
    test("[2L,2,1,1,(byte)2].unique()", Utils.listOf(2L,1,(byte)2));
    test("[2,2,1,1,2].unique()", Utils.listOf(2,1,2));
    test("def x = [1]; x.unique()", Utils.listOf(1));
    test("def x = [1,1]; x.unique()", Utils.listOf(1));
    test("def x = [2,2,1,1,2]; x.unique()", Utils.listOf(2,1,2));
    test("def x = [2,2,1,1,2]; def f = x.unique; f()", Utils.listOf(2,1,2));
    test("[[a:1],[b:2],[b:2],[a:1]].unique()", Utils.listOf(Utils.mapOf("a",1),Utils.mapOf("b",2),Utils.mapOf("a",1)));
    test("[[a:1],[b:2],[b:2],[a:1]].unique()", Utils.listOf(Utils.mapOf("a",1),Utils.mapOf("b",2),Utils.mapOf("a",1)));
    test("[a:1,b:2].unique().collectEntries()", Utils.mapOf("a",1,"b",2));
  }

  @Test public void collectionSort() {
    test("[].sort()", Utils.listOf());
    test("[].sort{it[1] <=> it[0]}", Utils.listOf());
    test("[1].sort{it[1] <=> it[0]}", Utils.listOf(1));
    test("[1,2].sort{it[1] <=> it[0]}", Utils.listOf(2, 1));
    test("[3,2,1].sort()", Utils.listOf(1, 2, 3));
    test("[3,3,(byte)2,4,1,2,5].sort()", Utils.listOf(1, (byte)2, 2, 3, 3, 4, 5));
    test("[3,3,4,1,2,2,5].sort{ a,b -> a <=> b }", Utils.listOf(1, 2, 2, 3, 3, 4, 5));
    test("def f = [3,2,1].sort; f()", Utils.listOf(1, 2, 3));
    test("def f = [3,2,1].sort; f{a,b -> b <=> a}", Utils.listOf(3, 2, 1));
    testError("def f = [3,2,1].sort; f('z')", "cannot be cast");
    test("[1,2,3].sort()", Utils.listOf(1, 2, 3));
    test("[3,2,1,4,5].sort{a,b -> b <=> a}", Utils.listOf(5, 4, 3, 2, 1));
    test("def x = [3,2,1,4,5].sort{a,b -> b <=> a}; x", Utils.listOf(5, 4, 3, 2, 1));
    test("[3,2,1,4,5].sort{it[1] <=> it[0]}", Utils.listOf(5, 4, 3, 2, 1));
    test("def x = [3,2,1,4,5]; x.sort{a,b -> b <=> a}", Utils.listOf(5, 4, 3, 2, 1));
    test("def x = [3,2,1,4,5]; x.map{sleep(0,it-1)+sleep(0,1)}.sort{a,b -> b <=> a}", Utils.listOf(5, 4, 3, 2, 1));
    test("def x = [3,2,1,4,5]; x.map{sleep(0,it-1)+sleep(0,1)}.sort(comparator:{a,b -> b <=> a})", Utils.listOf(5, 4, 3, 2, 1));
    test("def x = [3,2,1,4,5]; def f = x.map{sleep(0,it-1)+sleep(0,1)}.sort; f(comparator:{a,b -> sleep(0,b) <=> sleep(0,a)})", Utils.listOf(5, 4, 3, 2, 1));
    testError("def x = [3,2,1,4,5]; def f = x.map{sleep(0,it-1)+sleep(0,1)}.sort; f(x:1, comparator:{a,b -> sleep(0,b) <=> sleep(0,a)})", "no such parameter");
    test("def x = [3,2,1,4,5]; x.sort{it[1] <=> it[0]}", Utils.listOf(5, 4, 3, 2, 1));
    test("def x = [3,2,1,4,5]; def f = x.sort; f{a,b -> b <=> a}", Utils.listOf(5, 4, 3, 2, 1));
    test("def x = [3,2,1,4,5]; def f = x.sort; f{it[1] <=> it[0]}", Utils.listOf(5, 4, 3, 2, 1));
    testError("def x = [3,2,'a',4,5]; def f = x.sort{it[1] <=> it[0]}", "cannot compare");
    test("def x = [a:1,x:4,e:3,g:7]; x.sort{a,b -> a[0] <=> b[0]}",
         Utils.listOf(Utils.listOf("a", 1), Utils.listOf("e", 3), Utils.listOf("g", 7), Utils.listOf("x", 4)));
    test("def x = [a:1,x:4,e:3,g:7]; x.sort{it[0][0] <=> it[1][0]}",
         Utils.listOf(Utils.listOf("a", 1), Utils.listOf("e", 3), Utils.listOf("g", 7), Utils.listOf("x", 4)));
    test("def x = [a:1,x:4,e:3,g:7]; x.sort{sleep(0,it[0][0]) <=> sleep(0,it[1][0])}",
         Utils.listOf(Utils.listOf("a", 1), Utils.listOf("e", 3), Utils.listOf("g", 7), Utils.listOf("x", 4)));
    test("def x = [a:1,x:4,e:3,g:7]; x.sort(comparator:{sleep(0,it[0][0]) <=> sleep(0,it[1][0])})",
         Utils.listOf(Utils.listOf("a", 1), Utils.listOf("e", 3), Utils.listOf("g", 7), Utils.listOf("x", 4)));
    test("def x = [a:1,x:4,e:3,g:7]; def f = x.sort; f(comparator:{sleep(0,it[0][0]) <=> sleep(0,it[1][0])})",
         Utils.listOf(Utils.listOf("a", 1), Utils.listOf("e", 3), Utils.listOf("g", 7), Utils.listOf("x", 4)));
    testError("def x = [a:1,x:4,e:3,g:7]; def f = x.sort; f(x:1, comparator:{sleep(0,it[0][0]) <=> sleep(0,it[1][0])})", "no such parameter");
    testError("def x = [a:1,x:4,e:3,g:7]; def f = x.sort; f(comparatorx:{sleep(0,it[0][0]) <=> sleep(0,it[1][0])})", "no such parameter");
    test("'afedcba'.sort().join()", "aabcdef");
    test("'afedcba'.sort{a,b -> a <=> b}.join()", "aabcdef");
    test("'afedcba'.sort{a,b -> b <=> a}.join()", "fedcbaa");
    test("''.sort{a,b -> b <=> a}.join()", "");
    testError("[[a:1],[b:2]].sort()", "cannot compare objects of type map");
    test("[[1],[2]].sort()", Utils.listOf(Utils.listOf(1),Utils.listOf(2)));
    test("[[2],[1]].sort()", Utils.listOf(Utils.listOf(1),Utils.listOf(2)));
    test("[[1,2],[1]].sort()", Utils.listOf(Utils.listOf(1),Utils.listOf(1,2)));
    test("[[1,2],[1]].sort{ a,b -> b <=> a }", Utils.listOf(Utils.listOf(1,2),Utils.listOf(1)));
  }

  @Test public void largeSort() {
    useAsyncDecorator = false;

    final int SORT_SIZE = ThreadLocalRandom.current().nextInt(500);
    List<Integer> randomNums = IntStream.range(0, SORT_SIZE)
                                        .mapToObj(i -> ThreadLocalRandom.current().nextInt(100000))
                                        .collect(Collectors.toList());
    ArrayList<Integer> sorted = new ArrayList(randomNums);
    sorted.sort(null);
    test("" + randomNums + ".sort{ a,b -> a <=> b }", sorted);
    test("" + randomNums + ".sort()", sorted);
    test("" + randomNums + ".sort{ a,b -> sleep(sleep(0,0),a) <=> sleep(0,sleep(0,b)) }", sorted);
  }

  @Test public void listAddAt() {
    test("[].add(1)", Utils.listOf(1));
    test("[].add(element:1)", Utils.listOf(1));
    test("def x = []; def f = x.add; f(element:1)", Utils.listOf(1));
    testError("[].add(elemx:1)", "no such parameter");
    testError("def f = [].add; f(elemx:1)", "missing value");
    test("[].add([])", Utils.listOf(Utils.listOf()));
    test("def x = []; x.add([])", Utils.listOf(Utils.listOf()));
    test("def x = []; def f = x.add; f([])", Utils.listOf(Utils.listOf()));
    test("[].addAt(0,1)", Utils.listOf(1));
    test("def f = [].addAt; f(0,1)", Utils.listOf(1));
    test("[].addAt(0,1).addAt(0,2)", Utils.listOf(2,1));
    test("[].addAt(index:0,element:1).addAt(index:0,element:2)", Utils.listOf(2,1));
    test("def x = []; def f = x.addAt; f(index:0,element:1).addAt(index:0,element:2)", Utils.listOf(2,1));
    testError("def x = []; def f = x.addAt; f(indexx:0,element:1).addAt(index:0,element:2)", "missing value");
    testError("def x = []; def f = x.addAt; f(x:1, index:0,element:1).addAt(index:0,element:2)", "no such parameter");
    test("[].addAt(0,1).addAt(0,2).addAt(2,3)", Utils.listOf(2,1,3));
    test("[].addAt(0,1).addAt(0,2).addAt(2,3).addAt(-1,4)", Utils.listOf(2,1,4,3));
    test("[].addAt(0,1).addAt(0,2).addAt(2,3).add(4)", Utils.listOf(2,1,3,4));
    test("def x = []; x.addAt(0,1)", Utils.listOf(1));
    test("def x = []; def f = x.addAt; f(0,1)", Utils.listOf(1));
    test("def x = [].addAt(0,1); x.addAt(0,2)", Utils.listOf(2,1));
    test("def x = []; x.addAt(0,1).addAt(0,2).addAt(2,3)", Utils.listOf(2,1,3));
    test("def x = [].addAt(0,1).addAt(0,2).addAt(2,3); x.addAt(-1,4)", Utils.listOf(2,1,4,3));
    test("def x = [].addAt(0,1).addAt(0,2).addAt(2,3); x.add(4)", Utils.listOf(2,1,3,4));
    test("def x = [2,1,3]; x.add(4)", Utils.listOf(2,1,3,4));
    test("def x = [2,1,3]; def f = x.add; f(4)", Utils.listOf(2,1,3,4));
    test("def x = [1,2,3]; x.add(4)", Utils.listOf(1,2,3,4));
  }

  @Test public void subList() {
    test("[].subList(0)", Utils.listOf());
    test("[1,2,3].subList(0,0)", Utils.listOf());
    test("[1,2,3].subList(1,2)", Utils.listOf(2));
    test("[1,2,3].subList(1,3)", Utils.listOf(2,3));
    test("[1,2,3].subList(1,-1)", Utils.listOf(2));
    test("def x = []; x.subList(0)", Utils.listOf());
    test("def x = [1,2,3]; x.subList(1,2)", Utils.listOf(2));
    test("def x = [1,2,3]; x.subList(1,3)", Utils.listOf(2,3));
    test("def x = [1,2,3]; def f = x.subList; f(1,3)", Utils.listOf(2,3));
    test("[1,2,3].map{it}.subList(1,3)", Utils.listOf(2,3));
    test("[1,2,3].map{sleep(0,it)+sleep(0,0)}.subList(1,3)", Utils.listOf(2,3));
    test("[1,2,3,4,5].subList(2,4)", Utils.listOf(3,4));
    test("[1,2,3,4,5].subList(4,5)", Utils.listOf(5));
    test("[1,2,3,4,5].subList(start:4,end:5)", Utils.listOf(5));
    testError("[1,2,3,4,5].subList(startx:4,end:5,x:1)", "no such parameter");
    testError("[1,2,3,4,5].subList(start:4,end:5,x:1)", "no such parameter");
    testError("def x = [1,2,3,4,5]; def f = x.subList; f(startx:4,end:5,x:1)", "missing value");
    testError("def f = [1,2,3,4,5].subList; f(start:4,end:5,x:1)", "no such parameter");
    test("[1,2,3,4,5].subList(2)", Utils.listOf(3,4,5));
    test("[1,2,3,4,5].subList(0)", Utils.listOf(1,2,3,4,5));
    test("[1,2,3,4,5].subList(5)", Utils.listOf());
    test("'abcdef'.subList(2,4).join()", "cd");
    test("'abcde'.subList(4,5).join()", "e");
    test("'abcde'.subList(5).join()", "");
    test("'abcdef'.subList(2).join()", "cdef");
    test("def f = 'abcdef'.subList; f(2).join()", "cdef");
    test("10.subList(5,8)", Utils.listOf(5,6,7));
    test("def f = 10.subList; f(5,8)", Utils.listOf(5,6,7));
    test("10.subList(5)", Utils.listOf(5,6,7,8,9));
    test("5.map{it+5}.subList(0)", Utils.listOf(5,6,7,8,9));
    test("5.map{it+5}.subList(4,5)", Utils.listOf(9));
    test("5.map{it+5}.subList(start:4,end:5)", Utils.listOf(9));
    test("5.map{sleep(0,it)+sleep(0,5)}.subList(start:4,end:5)", Utils.listOf(9));
    test("def f = 5.map{sleep(0,it)+sleep(0,5)}.subList; f(start:4,end:5)", Utils.listOf(9));
    testError("5.map{it+5}.subList(start:4,endx:5)", "no such parameter");
    testError("def f = 5.map{it+5}.subList; f(start:4,endx:5)", "no such parameter");
    test("5.map{it+5}.subList(5)", Utils.listOf());
    test("[a:1,b:2,c:3].subList(1,3)", Utils.listOf(Utils.listOf("b",2),Utils.listOf("c",3)));
    test("[a:1,b:2,c:3].subList(start:1,end:3)", Utils.listOf(Utils.listOf("b",2),Utils.listOf("c",3)));
    test("def f = [a:1,b:2,c:3].subList; f(start:1,end:3)", Utils.listOf(Utils.listOf("b",2),Utils.listOf("c",3)));
    test("def f = [a:1,b:2,c:3].subList; f(1,3)", Utils.listOf(Utils.listOf("b",2),Utils.listOf("c",3)));
    test("[a:1,b:2,c:3].subList(1)", Utils.listOf(Utils.listOf("b",2),Utils.listOf("c",3)));
    test("[a:1,b:2,c:3].subList(0)", Utils.listOf(Utils.listOf("a",1),Utils.listOf("b",2),Utils.listOf("c",3)));
    test("[a:1,b:2,c:3].subList(2,3)", Utils.listOf(Utils.listOf("c",3)));
    test("[a:1,b:2,c:3].subList(3)", Utils.listOf());
    test("def f = [a:1,b:2,c:3].subList; f(3)", Utils.listOf());
    test("def x = [1,2,3,4,5]; x.subList(2,4)", Utils.listOf(3,4));
    test("def x = [1,2,3,4,5]; x.subList(4,5)", Utils.listOf(5));
    testError("def x = [1,2,3,4,5]; x.subList(4,6)", "indexoutofbounds");
    test("def x = [1,2,3,4,5]; x.subList(2)", Utils.listOf(3,4,5));
    test("def x = [1,2,3,4,5]; x.subList(0)", Utils.listOf(1,2,3,4,5));
    test("def x = [1,2,3,4,5]; x.subList(5)", Utils.listOf());
    test("def x = [1,2,3,4,5]; x.subList(-1)", Utils.listOf(5));
    test("def x = [1,2,3,4,5]; x.subList(-5)", Utils.listOf(1,2,3,4,5));
    testError("def x = [1,2,3,4,5]; x.subList(-6)", "indexoutofbounds");
    test("List x = [1,2,3,4,5]; x.subList(-1)", Utils.listOf(5));
    test("List x = [1,2,3,4,5]; x.subList(-5)", Utils.listOf(1,2,3,4,5));
    testError("List x = [1,2,3,4,5]; x.subList(-6)", "indexoutofbounds");
    test("List x = [1,2,3,4,5]; x.subList(-2,-1)", Utils.listOf(4));
    test("List x = [1,2,3,4,5]; x.subList(2,-1)", Utils.listOf(3,4));
    test("List x = [1,2,3,4,5]; x.subList(-5,-2)", Utils.listOf(1,2,3));
    testError("List x = [1,2,3,4,5]; x.subList(-6,-1)", "indexoutofbounds");
    test("def x = [1,2,3,4,5]; def f = x.subList; f(5)", Utils.listOf());
    test("def x = 'abcdef'; x.subList(2,4).join()", "cd");
    test("def x = 'abcde'; x.subList(4,5).join()", "e");
    test("def x = 'abcde'; x.subList(5).join()", "");
    test("def x = 'abcdef'; x.subList(2).join()", "cdef");
    test("def x = 'abcdef'; def f = x.subList; f(2).join()", "cdef");
    test("def x = 10; x.subList(5,8)", Utils.listOf(5,6,7));
    test("def x = 10; x.subList(5)", Utils.listOf(5,6,7,8,9));
    test("def x = 5.map{it+5}; x.subList(0)", Utils.listOf(5,6,7,8,9));
    test("def x = 5.map{it+5}; x.subList(4,5)", Utils.listOf(9));
    test("def x = 5.map{it+5}; x.subList(5)", Utils.listOf());
    test("def x = 5.map{it+5}; def f = x.subList; f(5)", Utils.listOf());
    test("def x = [a:1,b:2,c:3]; x.subList(1,3)", Utils.listOf(Utils.listOf("b",2),Utils.listOf("c",3)));
    test("def x = [a:1,b:2,c:3]; def f = x.subList; f(1,3)", Utils.listOf(Utils.listOf("b",2),Utils.listOf("c",3)));
    test("def x = [a:1,b:2,c:3]; x.subList(1)", Utils.listOf(Utils.listOf("b",2),Utils.listOf("c",3)));
    test("def x = [a:1,b:2,c:3]; x.subList(0)", Utils.listOf(Utils.listOf("a",1),Utils.listOf("b",2),Utils.listOf("c",3)));
    test("def x = [a:1,b:2,c:3]; x.subList(2,3)", Utils.listOf(Utils.listOf("c",3)));
    test("def x = [a:1,b:2,c:3]; x.subList(3)", Utils.listOf());
    test("def x = [a:1,b:2,c:3]; x.subList(-1)", Utils.listOf(Utils.listOf("c",3)));
    test("def x = [a:1,b:2,c:3]; x.subList(-2,-1)", Utils.listOf(Utils.listOf("b",2)));
    test("def x = [a:1,b:2,c:3]; x.map().subList(1,3)", Utils.listOf(Utils.listOf("b",2),Utils.listOf("c",3)));
    test("def x = [a:1,b:2,c:3]; def f = x.map().subList; f(1,3)", Utils.listOf(Utils.listOf("b",2),Utils.listOf("c",3)));
    test("def x = [a:1,b:2,c:3]; x.map().subList(1)", Utils.listOf(Utils.listOf("b",2),Utils.listOf("c",3)));
    test("def x = [a:1,b:2,c:3]; x.map().subList(0)", Utils.listOf(Utils.listOf("a",1),Utils.listOf("b",2),Utils.listOf("c",3)));
    test("def x = [a:1,b:2,c:3]; x.map().subList(2,3)", Utils.listOf(Utils.listOf("c",3)));
    test("def x = [a:1,b:2,c:3]; x.map().subList(3)", Utils.listOf());
    test("def x = [a:1,b:2,c:3]; x.map().subList(-1)", Utils.listOf(Utils.listOf("c",3)));
    test("def x = [a:1,b:2,c:3]; x.map().subList(-2,-1)", Utils.listOf(Utils.listOf("b",2)));
    test("[1,2,3,4,5].map().subList(-2)", Utils.listOf(4,5));
    test("[1,2,3,4,5].subList(-2)", Utils.listOf(4,5));
    testError("[1,2,3,4,5].subList(-2,0)", "IllegalArgument");
    testError("[1,2,3,4,5].subList(-2,1)", "IllegalArgument");
    testError("[1,2,3,4,5].map().subList(-2,0)", "IllegalArgument");
    testError("[1,2,3,4,5].map().subList(-2,1)", "IllegalArgument");
    testError("[1,2,3,4,5].subList(1,(byte)254)",  "IndexOutOfBounds");
    testError("[1,2,3,4,5].subList((byte)254)",  "IllegalArgument");
  }

  @Test public void mapRemove() {
    testError("Map m = null; m.remove('a')", "null object");
    testError("def m = null; m.remove('a')", "null value");
    test("[:].remove('a')", null);
    test("[b:2].remove('a')", null);
    test("Map m = [:]; m.remove('a')", null);
    test("Map m = [:]; m.remove('a'); m", Utils.mapOf());
    test("def m = [:]; m.remove('a'); m", Utils.mapOf());
    test("Map m = [a:1]; m.remove('a')", 1);
    test("def m = [a:1]; m.remove('a')", 1);
    test("Map m = [a:1]; m.remove('a'); m", Utils.mapOf());
    test("Map m = [a:1]; m.remove(key:'a'); m", Utils.mapOf());
    testError("Map m = [a:1]; m.remove(keyx:'a'); m", "no such parameter");
    test("Map m = [a:1]; def f = m.remove; f(key:'a'); m", Utils.mapOf());
    test("def m = [a:1]; def f = m.remove; f(key:'a'); m", Utils.mapOf());
    testError("Map m = [a:1]; def f = m.remove; f(keyx:'a'); m", "missing value");
    test("def m = [a:1]; m.remove('a'); m", Utils.mapOf());
    test("def m = [a:1]; def f = m.remove; f('a')", 1);
    test("def m = [a:1]; def f = m.remove; f('a'); m", Utils.mapOf());
    test("def m = [a:1,b:2]; def f = m.remove; f('a')", 1);
    test("def m = [a:1,b:2]; def f = m.remove; f('a'); m", Utils.mapOf("b",2));
    test("def m = [a:1,b:2]; def f = m.remove; f('c'); m", Utils.mapOf("a",1,"b",2));
  }

  @Test public void listRemove() {
    testError("List m = null; m.remove(0)", "null object");
    testError("def m = null; m.remove(0)", "null value");
    testError("[].remove(0)", "too large");
    testError("def x = []; x.remove(0)", "too large");
    test("[2].remove(0)", 2);
    test("[2].remove(-1)", 2);
    testError("[2].remove(-2)", "out of bounds");
    test("def x = [2]; x.remove(0)", 2);
    test("def x = [2]; x.remove(0); x", Utils.listOf());
    test("[1,2,3].remove(1)", 2);
    test("def x = [1,2,3]; x.remove(0)", 1);
    test("def x = [1,2,3]; x.remove(0); x", Utils.listOf(2,3));
    test("def x = [1,2,3]; x.remove(1)", 2);
    test("def x = [1,2,3]; x.remove(1); x", Utils.listOf(1,3));
    test("def x = [1,2,3]; x.remove(2)", 3);
    test("def x = [1,2,3]; x.remove(2); x", Utils.listOf(1,2));
    test("def x = [1,2,3]; x.remove(-3)", 1);
    test("def x = [1,2,3]; x.remove(index:-3)", 1);
    test("def x = [1,2,3]; def f = x.remove; f(index:-3)", 1);
    testError("def x = [1,2,3]; x.remove(indexx:-3)", "missing value");
    testError("def x = [1,2,3]; def f = x.remove; f(indexx:-3)", "missing value");
    test("def x = [1,2,3]; x.remove(-3); x", Utils.listOf(2,3));
    test("def x = [1,2,3]; x.remove(-2)", 2);
    test("def x = [1,2,3]; x.remove(-2); x", Utils.listOf(1,3));
    test("def x = [1,2,3]; x.remove(-1)", 3);
    test("def x = [1,2,3]; x.remove(-1); x", Utils.listOf(1,2));
    test("def x = [1,2,3]; def f = x.remove; f(-1); x", Utils.listOf(1,2));
    testError("[1,2,3].map{it}.remove(0)", "no such method");
    test("[1,null,2].remove(1)", null);
    test("[1,null,2].remove(1)", null);
    test("[1,null,2].remove(1)", null);
    test("def x = [1,null,2]; x.remove(1)", null);
    test("def x = [1,null,2]; x.remove(1); x", Utils.listOf(1,2));
    test("def x = [1,null,2]; x.remove(2)", 2);
    test("def x = [1,null,2]; x.remove(2); x.size()", 2);
    test("def x = [1,null,2]; x.remove(2); x[1]", null);
  }

  @Test public void timestamp() {
    test("timestamp() > 50*356*86400*1000", true); // more than 50 yrs since epoch started in 1970
    test("def f = timestamp; f() > 0", true);
    //    test("def start = nanoTime(); sleep(2); nanoTime() - start > 100000", true);
    //    test("def start = nanoTime(); sleep(2); nanoTime() - start < 3000000", true);
  }

  @Test public void sprintf() {
    test("sprintf('x')", "x");
    test("sprintf('x')", "x");
    test("sprintf('%s','x')", "x");
    test("sprintf('%s%d','x',1)", "x1");
    testError("sprintf(formatx:'%s%d',args:['x',1])", "no such parameter");
    testError("sprintf(format:'%s%d',argsx:['x',1])", "no such parameter");
    testError("def f = sprintf(format:'%s%d',argsx:['x',1])", "no such parameter");
    test("sprintf(format:'%s%d',args:['x',1])", "x1");
    test("sprintf(format:'x1')", "x1");
    test("sprintf(format:'x1',args:[])", "x1");
    test("sprintf(format:'%s',args:['x1'])", "x1");
    testError("sprintf(format:'%s',args:'x1')", "cannot cast argument of type string to parameter type of list");
    test("def f = sprintf; f('x')", "x");
    test("def f = sprintf; f('x')", "x");
    test("def f = sprintf; f('%s','x')", "x");
    test("def f = sprintf; f('%s%d','x',1)", "x1");
    test("def f = sprintf; f(format:'%s%d',args:['x',1])", "x1");
    testError("sprintf('%s%d','x','y')", "bad format string");
    testError("def f = sprintf; f('%s%d','x','y')", "bad format string");
    testError("sprintf('%zs%d','x','y')", "bad format string");
    testError("sprintf()", "missing mandatory argument");
    testError("def f = sprintf; f()", "missing mandatory argument");
    testError("sprintf(format:'%s%d',args:['x','a'])", "bad format string");
    test("def b = (byte)200; sprintf('%d', b)", "200");
    testError("sprintf(null, 1)", "null");
    testError("def f = null; sprintf(f, 1)", "null");
    testError("String f = null; sprintf(f, 1)", "null");
    testError("sprintf(format:null, args:[1])", "null");
    test("def v = [f:null]; eval('sprintf(f, 1)', v); v.'$error' != null", true);
  }

  @Test public void asNum() {
    testError("'1'.asNum(1)", "base was 1 but must be at least 2");
    testError("'1'.asNum(37)", "base was 37 but must be no more than 36");
    testError("'az'.asNum()", "invalid character for number with base 10");
    testError("''.asNum()", "empty string cannot be converted");
    test("'1'.asNum()", 1L);
    test("'0'.asNum()", 0L);
    test("'10'.asNum(2)", 2L);
    test("'aa'.asNum(16)", 0xaaL);
    test("'aa'.asNum(base:16)", 0xaaL);
    test("def x = 'aa'; x.asNum(base:16)", 0xaaL);
    test("def x = 'aa'; def f = x.asNum; f(base:16)", 0xaaL);
    testError("'aa'.asNum(basex:16)", "no such parameter");
    testError("def f = 'aa'.asNum; f(basex:16)", "no such parameter");
    testError("def x = 'aa'; def f = x.asNum; f(basex:16)", "no such parameter");
    test("'abcdef'.asNum(16)", 0xABCDEFL);
    test("'7abcdef012345678'.asNum(16)", 0x7abcdef012345678L);
    test("def s = '7abcdef012345678'; s.asNum(16)", 0x7abcdef012345678L);
    test("def s = '7abcdef012345678'; def f = s.asNum; f(16)", 0x7abcdef012345678L);
    testError("'AABCDEF0123456789'.asNum(16)", "number is too large");
  }

  @Test public void toBase() {
    test("((byte)1).toBase(10)", "1");
    test("((byte)-1).toBase(10)", "255");
    test("((byte)255).toBase(16)", "FF");
    test("((byte)-1).toBase(16)", "FF");
    test("1.toBase(10)", "1");
    test("1L.toBase(10)", "1");
    testError("1.0.toBase(10)", "no such method");
    testError("1.0D.toBase(10)", "no such method");
    test("0b1010101.toBase(2)", "1010101");
    test("0b1010101.toBase(16)", "55");
    test("0xAbCdEf012345L.toBase(16)", "ABCDEF012345");
    test("def x = 0xAbCdEf012345L; x.toBase(16)", "ABCDEF012345");
    test("def x = 0xAbCdEf012345L; def f = x.toBase; f(16)", "ABCDEF012345");
    test("-6.toBase(16)", "FFFFFFFA");
    test("def x = (byte)-6; x.toBase(16)", "FA");
    test("def x = -6; x.toBase(16)", "FFFFFFFA");
    test("def x = -6; x.toBase(base:16)", "FFFFFFFA");
    testError("def x = -6; x.toBase(basex:16)", "missing value");
    test("def x = -6; def f = x.toBase; f(base:16)", "FFFFFFFA");
    testError("def x = -6; def f = x.toBase; f(basex:16)", "missing value");
    test("def x = -6; def f = x.toBase; f(16)", "FFFFFFFA");
    test("def x = -6L; def f = x.toBase; f(16)", "FFFFFFFFFFFFFFFA");
    test("def x = -6L; def f = x.toBase; f(16).asNum(16)", -6L);
    test("123456789.toBase(36)", "21I3V9");
    testError("123456789.toBase(37)", "base must be between 2 and 36");
    testError("123456789.toBase(1)", "base must be between 2 and 36");
    test("123456789L.toBase(36)", "21I3V9");
    testError("123456789L.toBase(37)", "base must be between 2 and 36");
    testError("123456789L.toBase(1)", "base must be between 2 and 36");
  }

  @Test public void grouped() {
    testError("[1,2,3,4].grouped(-1)", "must be >= 0");
    test("[].grouped(2)", Utils.listOf());
    test("[a:1,b:2,c:3,d:4].grouped(2)", Utils.listOf(Utils.listOf(Utils.listOf("a",1),Utils.listOf("b",2)),Utils.listOf(Utils.listOf("c",3),Utils.listOf("d",4))));
    test("[1,2].grouped(0)", Utils.listOf(1,2));
    test("def x = 0; [1,2].grouped(x)", Utils.listOf(1,2));
    testError("[1,2].grouped(-1)", "value for grouped() must be >= 0");
    test("[1,2].grouped(1)", Utils.listOf(Utils.listOf(1),Utils.listOf(2)));
    test("def x = 1; [1,2].grouped(x)", Utils.listOf(Utils.listOf(1),Utils.listOf(2)));
    test("[1,2].grouped(2)", Utils.listOf(Utils.listOf(1,2)));
    test("def x = 2; [1,2].grouped(x)", Utils.listOf(Utils.listOf(1,2)));
    test("[1].grouped(2)", Utils.listOf(Utils.listOf(1)));
    test("[1,2,3,4].grouped(2)", Utils.listOf(Utils.listOf(1,2),Utils.listOf(3,4)));
    test("[1,2,3].grouped(2)", Utils.listOf(Utils.listOf(1,2),Utils.listOf(3)));
    test("[1,2,3,4].map{sleep(0,it)+sleep(0,0)}.grouped(2)", Utils.listOf(Utils.listOf(1,2),Utils.listOf(3,4)));
    test("[1,2,3].map{sleep(0,it)+sleep(0,0)}.grouped(2)", Utils.listOf(Utils.listOf(1,2),Utils.listOf(3)));
    test("[1,2,3,4].map{sleep(0,it)+sleep(0,0)}.grouped(2).map{sleep(0,it)}", Utils.listOf(Utils.listOf(1,2),Utils.listOf(3,4)));
    test("def f = [1,2,3,4].map{sleep(0,it)+sleep(0,0)}.grouped; f(2).map{sleep(0,it)}", Utils.listOf(Utils.listOf(1,2),Utils.listOf(3,4)));
  }

  @Test public void windowSliding() {
    testError("[].windowSliding(-1)", "size must be >= 0");
    test("[].windowSliding(0)", Utils.listOf());
    test("def f = [].windowSliding; f(0)", Utils.listOf());
    test("[].windowSliding(1)", Utils.listOf());
    test("[].windowSliding(2)", Utils.listOf());
    test("[1,2].windowSliding(0)", Utils.listOf(1,2));
    test("def x = 0; [1,2].windowSliding(x)", Utils.listOf(1,2));
    test("[1,2].windowSliding(1)", Utils.listOf(Utils.listOf(1),Utils.listOf(2)));
    test("def x = 1; [1,2].windowSliding(x)", Utils.listOf(Utils.listOf(1),Utils.listOf(2)));
    test("[1,2].windowSliding(2)", Utils.listOf(Utils.listOf(1,2)));
    test("def x = 2; [1,2].windowSliding(x)", Utils.listOf(Utils.listOf(1,2)));
    test("[1,2].windowSliding(5)", Utils.listOf(Utils.listOf(1,2)));
    test("[1,2].windowed(1)", Utils.listOf(Utils.listOf(1),Utils.listOf(2)));
    test("def x = 1; [1,2].windowed(x)", Utils.listOf(Utils.listOf(1),Utils.listOf(2)));
    test("[1,2].windowed(2)", Utils.listOf(Utils.listOf(1,2)));
    test("def x = 2; [1,2].windowed(x)", Utils.listOf(Utils.listOf(1,2)));
    test("[1,2].windowed(5)", Utils.listOf(Utils.listOf(1,2)));
    test("[1,2,3].windowSliding(2)", Utils.listOf(Utils.listOf(1,2),Utils.listOf(2,3)));
    test("[1,2,3].windowSliding(4)", Utils.listOf(Utils.listOf(1,2,3)));
    test("[1].windowSliding(2)", Utils.listOf(Utils.listOf(1)));
    test("[1,2,3,4].windowSliding(2)", Utils.listOf(Utils.listOf(1,2),Utils.listOf(2,3),Utils.listOf(3,4)));
    test("[1,2,3,4].windowSliding(3)", Utils.listOf(Utils.listOf(1,2,3),Utils.listOf(2,3,4)));
    test("[1,2,3,4].map{sleep(0,it)+sleep(0,0)}.windowSliding(2)", Utils.listOf(Utils.listOf(1,2),Utils.listOf(2,3),Utils.listOf(3,4)));
    test("[1,2,3].map{sleep(0,it)+sleep(0,0)}.windowSliding(2)", Utils.listOf(Utils.listOf(1,2),Utils.listOf(2,3)));
    test("[1,2,3,4].map{sleep(0,it)+sleep(0,0)}.windowSliding(2).map{sleep(0,it)}", Utils.listOf(Utils.listOf(1,2),Utils.listOf(2,3),Utils.listOf(3,4)));
    test("[a:1,b:2,c:3,d:4].windowSliding(2)", Utils.listOf(Utils.listOf(Utils.listOf("a",1),Utils.listOf("b",2)),Utils.listOf(Utils.listOf("b",2),Utils.listOf("c",3)),Utils.listOf(Utils.listOf("c",3),Utils.listOf("d",4))));
    test("def f = [a:1,b:2,c:3,d:4].windowSliding; f(2)", Utils.listOf(Utils.listOf(Utils.listOf("a",1),Utils.listOf("b",2)),Utils.listOf(Utils.listOf("b",2),Utils.listOf("c",3)),Utils.listOf(Utils.listOf("c",3),Utils.listOf("d",4))));
  }

  @Test public void sqrt() {
    test("((byte)4).sqrt()", 2);
    test("((byte)-1).sqrt()", Math.sqrt(255));
    test("4.sqrt()", 2);
    test("4.sqrt() + 4.sqrt()", 4);
    test("(123456789L*123456789L).sqrt()", 123456789);
    test("(12345678901.0*12345678901.0).sqrt()", "#12345678901");
    test("def f = (12345678901.0*12345678901.0).sqrt; f()", "#12345678901");
    //    test("(12345678901.0*12345678901.0).sqrt()", "#12345678901.0");
    //    test("def f = (12345678901.0*12345678901.0).sqrt; f()", "#12345678901.0");
    test("(0.1234D*0.1234D).sqrt()", 0.1234D);
    test("def f = (0.1234D*0.1234D).sqrt; f()", 0.1234D);
    testError("-1.sqrt()", "square root of negative number");
    testError("-1.0.sqrt()", "square root of negative number");
    testError("-1.0D.sqrt()", "square root of negative number");
    testError("-1L.sqrt()", "square root of negative number");
    test("def x = 4; x.sqrt()", 2);
    test("def x = (123456789L*123456789L); x.sqrt()", 123456789);
    test("def x = (12345678901.0*12345678901.0); x.sqrt()", "#12345678901");
    //    test("def x = (12345678901.0*12345678901.0); x.sqrt()", "#12345678901.0");
    test("def x = (0.1234D*0.1234D); x.sqrt()", 0.1234D);
    test("def x = (0.1234D*0.1234D); def f = x.sqrt; f()", 0.1234D);
    testError("def x = -1; x.sqrt()", "square root of negative number");
    testError("def x = -1.0; x.sqrt()", "square root of negative number");
    testError("def x = -1.0D; x.sqrt()", "square root of negative number");
    testError("def x = -1L; x.sqrt()", "square root of negative number");
  }

  @Test public void sqr() {
    test("2.sqr().sqrt()", 2);
    test("2.sqr() + 2.sqr()", 8);
    test("((byte)2).sqr() + ((byte)2).sqr()", 8);
    test("((byte)-2).sqr() + ((byte)-2).sqr()", (256-2)*(256-2)*2);
    test("123456789L.sqr().sqrt()", 123456789);
    test("12345678901.0.sqr().sqrt()", "#12345678901");
    //    test("12345678901.0.sqr().sqrt()", "#12345678901.0");
    test("0.1234D.sqr().sqrt()", 0.1234D);
    test("-1.sqr()", 1);
    test("def f = -1.sqr; f()", 1);
    test("-4.sqr()", 16);
    test("-4L.sqr()", 16L);
    test("def f = -4L.sqr; f()", 16L);
    test("def x = 4; x.sqr()", 16);
    test("def x = -4; x.sqr()", 16);
    test("def x = 4L; x.sqr()", 16L);
    test("def x = -4L; x.sqr()", 16L);
    test("def x = 4.01; x.sqr()", "#16.0801");
    test("def x = -4.01; x.sqr()", "#16.0801");
    test("def x = 4.0D; x.sqr()", 16D);
    test("def x = 4.0D; def f = x.sqr; f()", 16D);
    test("def x = -4.0D; x.sqr()", 16D);
    test("def x = 123456789L; x.sqr()", 123456789L*123456789L);
    test("def x = 123456789.0; x.sqr()", "#" + 123456789L*123456789L + ".00");
    test("def x = 0.1234D; x.sqr()", 0.1234D * 0.1234D);
    test("def f = 0.1234D.sqr; f()", 0.1234D * 0.1234D);
  }

  @Test public void pow() {
    test("1.pow(1)", 1);
    test("2.pow(0)", 1);
    test("0.pow(1)", 0);
    test("1L.pow(1)", 1L);
    test("2L.pow(0)", 1L);
    test("0L.pow(1)", 0L);
    test("1D.pow(1)", 1D);
    test("2D.pow(0)", 1D);
    test("0D.pow(1)", 0D);
    test("1.0.pow(0)", "#1");
    test("1.0.pow(1)", "#1.0");
    test("1.00.pow(1)", "#1.00");
    test("((Decimal)1).pow(1)", "#1");
    test("2.0.pow(0)", "#1");
    test("0.0.pow(1)", "#0.0");
    test("((Decimal)0).pow(1)", "#0");
    test("2.pow(10)", 1024);
    test("((byte)4).pow(0)", 1);
    test("((byte)-4).pow(1)", 256-4);
    test("4.pow(0)", 1);
    test("((byte)4).pow(0.5)", 2.0);
    test("4.pow(0.5)", 2.0);
    test("4.pow(3)", 64);
    test("16.pow(-0.5)", 0.25);
    test("def f = 16.pow; f(-0.5)", 0.25);
    test("-4.pow(-1)", -0.25);
    test("4L.pow(0)", 1L);
    test("4L.pow(0.5)", 2.0);
    test("4L.pow(3)", 64L);
    test("def f = 4L.pow; f(3)", 64L);
    test("16L.pow(-0.5)", 0.25);
    test("-4L.pow(-1)", -0.25);
    test("4.0.pow(0.5)", 2.0);
    test("4.0.pow(3)", "#64.000");
    test("16.0.pow(-0.5)", 0.25);
    test("-4.0.pow(0)", "#1");
    test("-4.0.pow(-1)", -0.25);
    test("0.0D.pow(0)", 1.0);
    test("4.0D.pow(0.5)", 2.0);
    test("4.0D.pow(3)", 64.0);
    test("4.0D.pow(3) + 4.0D.pow(3)", 128.0);
    test("16.0D.pow(-0.5)", 0.25);
    test("def f = 16.0D.pow; f(-0.5)", 0.25);
    test("-4.0D.pow(-1)", -0.25);
    test("(1234567890.0*1234567890.0).pow(0.5) == 1234567890.0", true);
    test("(1234567890L*1234567890L).pow(0.5)", 1234567890.0);
    test("def x = 4; x.pow(0.5)", 2.0);
    test("def x = 4; x.pow(3)", 64);
    test("def x = 16; x.pow(-0.5)", 0.25);
    test("def x = -4; x.pow(-1)", -0.25);
    test("def x = 4L; x.pow(0.5)", 2.0);
    test("def x = 4L; x.pow(3)", 64L);
    test("def x = 16L; x.pow(-0.5)", 0.25);
    test("def x = 16L; def f = x.pow; f(-0.5)", 0.25);
    test("def x = -4L; x.pow(-1)", -0.25);
    test("def x = 4.0; x.pow(0.5)", 2.0);
    test("def x = 4.0; x.pow(3)", "#64.000");
    test("def x = 16.0; x.pow(-0.5)", 0.25);
    test("def x = -4.0; x.pow(-1)", -0.25);
    test("def x = 4.0D; x.pow(0.5)", 2.0);
    test("def x = 4.0D; x.pow(3)", 64.0);
    test("def x = 16.0D; x.pow(-0.5)", 0.25);
    test("def x = -4.0D; x.pow(-1)", -0.25);
    test("def x = (1234567890.0*1234567890.0); x.pow(0.5) == 1234567890.0", true);
    test("def x = (1234567890L*1234567890L); x.pow(0.5)", 1234567890.0);
    testError("-4.pow(0.5)", "illegal request");
    testError("-4.pow(-0.5)", "illegal request");
    testError("-4.0.pow(0.5)", "illegal request");
    testError("-4.0D.pow(0.5)", "illegal request");
    testError("-4L.pow(0.5)", "illegal request");
    test("6.map{ it as long }.map{ (it+1).pow(4) }.reduce(1){ p,it -> p * it }", 268738560000L);
    test("def x = 2\n12 / 2.pow(x)", 3);
    test("3L.pow(39)", 4052555153018976267L);
    test("2L.pow(62)", 4611686018427387904L);
    test("2.pow(63)", "#9223372036854775808");
    test("2.pow(10000)", "#19950631168807583848837421626835850838234968318861924548520089498529438830221946631919961684036194597899331129423209124271556491349413781117593785932096323957855730046793794526765246551266059895520550086918193311542508608460618104685509074866089624888090489894838009253941633257850621568309473902556912388065225096643874441046759871626985453222868538161694315775629640762836880760732228535091641476183956381458969463899410840960536267821064621427333394036525565649530603142680234969400335934316651459297773279665775606172582031407994198179607378245683762280037302885487251900834464581454650557929601414833921615734588139257095379769119277800826957735674444123062018757836325502728323789270710373802866393031428133241401624195671690574061419654342324638801248856147305207431992259611796250130992860241708340807605932320161268492288496255841312844061536738951487114256315111089745514203313820202931640957596464756010405845841566072044962867016515061920631004186422275908670900574606417856951911456055068251250406007519842261898059237118054444788072906395242548339221982707404473162376760846613033778706039803413197133493654622700563169937455508241780972810983291314403571877524768509857276937926433221599399876886660808368837838027643282775172273657572744784112294389733810861607423253291974813120197604178281965697475898164531258434135959862784130128185406283476649088690521047580882615823961985770122407044330583075869039319604603404973156583208672105913300903752823415539745394397715257455290510212310947321610753474825740775273986348298498340756937955646638621874569499279016572103701364433135817214311791398222983845847334440270964182851005072927748364550578634501100852987812389473928699540834346158807043959118985815145779177143619698728131459483783202081474982171858011389071228250905826817436220577475921417653715687725614904582904992461028630081535583308130101987675856234343538955409175623400844887526162643568648833519463720377293240094456246923254350400678027273837755376406726898636241037491410966718557050759098100246789880178271925953381282421954028302759408448955014676668389697996886241636313376393903373455801407636741877711055384225739499110186468219696581651485130494222369947714763069155468217682876200362777257723781365331611196811280792669481887201298643660768551639860534602297871557517947385246369446923087894265948217008051120322365496288169035739121368338393591756418733850510970271613915439590991598154654417336311656936031122249937969999226781732358023111862644575299135758175008199839236284615249881088960232244362173771618086357015468484058622329792853875623486556440536962622018963571028812361567512543338303270029097668650568557157505516727518899194129711337690149916181315171544007728650573189557450920330185304847113818315407324053319038462084036421763703911550639789000742853672196280903477974533320468368795868580237952218629120080742819551317948157624448298518461509704888027274721574688131594750409732115080498190455803416826949787141316063210686391511681774304792596709376");
    testError("2.pow(40000)", "maximum digits exceeded");
    test("2.0D.pow(0.5D)", 1.4142135623730951);
    test("1.5.pow(2)", "#2.25");
    test("2.5.pow(3)", "#15.625");
    test("2.pow(3 as Decimal)", "#8");
    test("2L.pow(3 as Decimal)", "#8");
    testError("11.pow(4611686018427387904L)", "maximum digits exceeded");
    testError("10D.pow(400)", "result too large");
    test("2.pow(40)", (long)Math.pow(2,40));
    test("2.pow('18.19' as Decimal)", 299044.36353261233D);
    testError("2.pow('18446744073709551619' as Decimal)", "exponent too large");
    test("(0 as Decimal).pow(4294967296L)", "#0");
    test("(0 as Decimal).pow(1)", "#0");
    test("(0 as Decimal).pow(0)", "#1");
    test("(1 as Decimal).pow(4294967296L)", "#1");
    test("(-1 as Decimal).pow(4294967296L)", "#1");
    test("(-1 as Decimal).pow(4294967295L)", "#-1");
    test("1.0.pow(4294967296L)", "#1");
    test("-1.0.pow(4294967296L)", "#1");
    test("0.0.pow(20000)", "#0");
    test("(1 as Decimal).pow(999999999 + 1)", "#1");
    test("(0 as Decimal).pow(999999999 + 1)", "#0");
    test("0.0.pow(999999999 + 1)", "#0");
  }

  @Test public void asyncCollectionClosures() {
    test("def x = [1,2,3].map{ sleep(1,it) * sleep(1,it) }; x.size()", 3);
    test("[1,2,3].map{ sleep(1,it) * sleep(1,it) }.size() == 3", true);
    test("def f = [1,2,3].map; f{ sleep(1,it) * sleep(1,it) }.size() == 3", true);
    test("[1,2,3].map{ sleep(1,it) * sleep(1,it) }", Utils.listOf(1,4,9));
    test("[1,2,3].map{ sleep(1,it) }.map{ sleep(1,it) * sleep(1,it) }", Utils.listOf(1,4,9));
    test("[a:1,b:2,c:3].map{ sleep(1,it) }.map{ sleep(sleep(1,1),it[1]) }.map{ sleep(1,it) * sleep(1,it) }", Utils.listOf(1,4,9));
    test("[a:1,b:2,c:3].map{ sleep(1,it) }.map{ \"${sleep(1,it[0])}:${sleep(1,it[1])*sleep(1,it[1])}\" }", Utils.listOf("a:1","b:4","c:9"));
    test("[1,2,3,4].filter{ sleep(1,true) }", Utils.listOf(1,2,3,4));
    test("[1,2,3,4].filter{ sleep(1,it) % 2 }", Utils.listOf(1,3));
    test("[1,2,3,4].filter{ sleep(1,it) % sleep(1,2) }", Utils.listOf(1,3));
    test("[1,2,3,4].filter{ sleep(1,true) }.filter{ sleep(1,it) % sleep(1,2) }", Utils.listOf(1,3));
    test("def x = 0; [1,2,3,4].each{ x += sleep(1,it) + sleep(1,it) }; x", 20);
    test("def x = 0; [1,2,3,4].map{ sleep(1,it) + sleep(1,it) }.each{ x += sleep(1,it) + sleep(1,it) }; x", 40);
    test("[1,2,3,4].collect{ sleep(1,it) }", Utils.listOf(1,2,3,4));
    test("[1,2,3,4].collect{ sleep(1,it) }.collect{ sleep(1,it) + sleep(1,it) }", Utils.listOf(2,4,6,8));
    test("[1,2,3,4].collect{ sleep(1,it) }.collect{ sleep(1,it) + sleep(1,it) }.size()", 4);
    test("def x = 0; def c = [1,2,3,4].collect{ sleep(1,it) }; c.each{ x += sleep(1,it) }; x", 10);
    test("def x = 0; [1,2,3,4].collect{ sleep(1,it) }.each{ x += sleep(1,it) }; x", 10);
    test("[1,2,3,4].map{ sleep(1,it) }.collect{ sleep(1,it) + sleep(1,it) }", Utils.listOf(2,4,6,8));
    test("def x = 0; [1,2,3,4].map{ sleep(1,it) }.collect{ sleep(1,it) + sleep(1,it) }.each{ x += sleep(1,it) }; x", 20);
    test("[1,2,3].map{ sleep(1,it) * sleep(1,it) }.filter{ sleep(1,it) > 3 }.collect{ sleep(1,it) + sleep(1,it) }", Utils.listOf(8,18));
    test("[5,4,1,3,2].sort{ a,b -> sleep(1,a) <=> b }", Utils.listOf(1,2,3,4,5));
    test("[5,4,1,3,2].sort{ a,b -> sleep(1,a) <=> sleep(1,b) }", Utils.listOf(1,2,3,4,5));
    test("[5,4,1,3,2].sort{ sleep(1,it[0]) <=> sleep(1,it[1]) }", Utils.listOf(1,2,3,4,5));
    test("[5,4,1,3,2].sort{ sleep(1,it[1]) <=> sleep(1,it[0]) }", Utils.listOf(5,4,3,2,1));
    test("[4,2,1,5,3].map{ sleep(1,it) * sleep(1,it) }.collect{ it+it }", Utils.listOf(32,8,2,50,18));
    test("[4,2,1,5,3].map{ sleep(1,it) * sleep(1,it) }.sort{ sleep(1,it[1]) <=> sleep(1,it[0]) }", Utils.listOf(25,16,9,4,1));
    test("sleep(0,[1,2,3].map{sleep(0,it)*sleep(0,it)})", Utils.listOf(1,4,9));
    test("def f = [1,2,3].map; sleep(0,f{sleep(0,it)*sleep(0,it)})", Utils.listOf(1,4,9));
    testError("def f(x){sleep(0,null) as int}; [1].map(f)", "null value cannot be coerced to int");
  }

  @Test public void toStringTest() {
    testError("null.toString()", "tried to invoke method on null");
    test("((byte)1).toString()", "1");
    test("((byte)123).toString()", "123");
    test("((byte)255).toString()", "255");
    test("1.toString()", "1");
    test("def x = 1; x.toString()", "1");
    test("def x = 1; def f = x.toString; f()", "1");
    test("[].toString()", "[]");
    test("[1,2,3].toString()", "[1, 2, 3]");
    test("[:].toString()", "[:]");
    test("[a:1].toString()", "[a:1]");
    test("[a:1,b:2].toString()", "[a:1, b:2]");
    test("['123':1,b:2].toString()", "['123':1, b:2]");
    test("['a b c':1,b:2].toString()", "['a b c':1, b:2]");
    test("[a:1,b:['x','y',[c:3]]].toString()", "[a:1, b:['x', 'y', [c:3]]]");
    test("1D.toString()", "1.0");
    test("1.0D.toString()", "1.0");
    test("1.0.toString()", "1.0");
    test("12345678901234L.toString()", "12345678901234");
    test("def x = []; x.toString()", "[]");
    test("def x = [1,2,3]; x.toString()", "[1, 2, 3]");
    test("def x = [:]; x.toString()", "[:]");
    test("def x = [a:1]; x.toString()", "[a:1]");
    test("def x = [a:1,b:2]; x.toString()", "[a:1, b:2]");
    test("def x = ['123':1,b:2]; x.toString()", "['123':1, b:2]");
    test("def x = ['a b c':1,b:2]; x.toString()", "['a b c':1, b:2]");
    test("def x = [a:1,b:['x','y',[c:3]]]; x.toString()", "[a:1, b:['x', 'y', [c:3]]]");
    test("def x = 1D; x.toString()", "1.0");
    test("def x = 1.0D; x.toString()", "1.0");
    test("def x = 1.0; x.toString()", "1.0");
    test("def x = 12345678901234L; x.toString()", "12345678901234");
    test("def x = ''; [a:1].each{ x += it.toString() }; x", "['a', 1]");
    test("def f(x) {x*x}; f.toString() =~ /Function@(\\d+)/", true);
    test("def f = { x -> x*x}; f.toString() =~ /Function@(\\d+)/", true);
    test("def x = 'abc'; def f = x.toString; f()", "abc");
    // For the moment toString() on iterators just returns "Iterator" to avoid having to make toString()
    // async for all object types.
    useAsyncDecorator = false;
    test("1.map{ it } as String", "[0]");
    test("1.map{ it }.toString()", "[0]");
    test("1.map{ sleep(0,it) } as String", "[0]");
    test("1.map{ sleep(0,it) }.toString()", "[0]");
    test("def x = ['abc']; [x,x].toString()", "[['abc'], ['abc']]");
    test("def x = ['abc']; [[x],[x]].toString()", "[[['abc']], [['abc']]]");
    test("def x = ['abc'] as String[]; [x,x].toString()", "[['abc'], ['abc']]");
    test("def x = [1] as int[]; [x,x].toString()", "[[1], [1]]");
    test("def x = [[1]] as int[][]; [x,x].toString()", "[[[1]], [[1]]]");
  }

  @Test public void toJson() {
    test("((byte)0).toJson()", "0");
    test("((byte)123).toJson()", "123");
    test("((byte)255).toJson()", "255");
    test("0.toJson()", "0");
    test("1.toJson()", "1");
    test("1L.toJson()", "1");
    test("-1.toJson()", "-1");
    test("-1L.toJson()", "-1");
    test("" + Long.MAX_VALUE + "L.toJson()", "" + Long.MAX_VALUE + "");
    test("'abc'.toJson()", "\"abc\"");
    test("1.234.toJson()", "1.234");
    test("[].toJson()", "[]");
    test("[:].toJson()", "{}");
    test("[1,2,3].toJson()", "[1,2,3]");
    test("[a:1,b:2,c:[1,2,3]].toJson()", "{\"a\":1,\"b\":2,\"c\":[1,2,3]}");
    test("class X { int i = 1 }; new X().toJson()", "{\"i\":1}");
    test("class X { String s = null }; new X().toJson()", "{\"s\":null}");
    test("class X { int i = 1, j = 2; def m = [a:1] }; new X().toJson()", "{\"i\":1,\"j\":2,\"m\":{\"a\":1}}");
    test("class X { int i = 1; long j = 2; double d = 1.23D; var b = 1.2345; var s = 'abc'; def m = [a:1]; List list =[1,2,3]; Map m2=[a:1,b:2] }; new X().toJson()", "{\"i\":1,\"j\":2,\"d\":1.23,\"b\":1.2345,\"s\":\"abc\",\"m\":{\"a\":1},\"list\":[1,2,3],\"m2\":{\"a\":1,\"b\":2}}");
    test("class X { int i = 1; long j = 2; double d = 1.23D; Decimal b = 1.2345; String s = null; def m = [a:1]; List list =[1,2,3]; Map m2=[a:1,b:2] }; new X().toJson()", "{\"i\":1,\"j\":2,\"d\":1.23,\"b\":1.2345,\"s\":null,\"m\":{\"a\":1},\"list\":[1,2,3],\"m2\":{\"a\":1,\"b\":2}}");
    test("class X { List l = []; int i = 1; long j = 2; double d = 1.23D; var b = 1.2345; var s = 'abc'; def m = [a:1]; List list =[1,2,3]; Map m2=[a:1,b:2] }; new X().toJson()", "{\"l\":[],\"i\":1,\"j\":2,\"d\":1.23,\"b\":1.2345,\"s\":\"abc\",\"m\":{\"a\":1},\"list\":[1,2,3],\"m2\":{\"a\":1,\"b\":2}}");
    test("class X { byte i = 1, j = 2; def m = [a:1] }; [x:new X()].toJson()", "{\"x\":{\"i\":1,\"j\":2,\"m\":{\"a\":1}}}");
    test("class X { int i = 1, j = 2; def m = [a:1] }; [x:new X()].toJson()", "{\"x\":{\"i\":1,\"j\":2,\"m\":{\"a\":1}}}");
    test("class X { int i = 1, j = 2; def m = [a:1]; X x = null }; [x:new X(x:new X())].toJson()", "{\"x\":{\"i\":1,\"j\":2,\"m\":{\"a\":1},\"x\":{\"i\":1,\"j\":2,\"m\":{\"a\":1},\"x\":null}}}");
    testError("class X { int i = 1, j = 2; def m = [a:1]; X x = null }; def x = new X(); x.x = x; x.toJson()", "StackOverflow");
    test("127.map{ it.asChar() }.join().toJson()", "\"\\u0000\\u0001\\u0002\\u0003\\u0004\\u0005\\u0006\\u0007\\b\\t\\n\\u000B\\f\\r\\u000E\\u000F\\u0010\\u0011\\u0012\\u0013\\u0014\\u0015\\u0016\\u0017\\u0018\\u0019\\u001A\\u001B\\u001C\\u001D\\u001E\\u001F !\\\"#$%&'()*+,-./0123456789:;<=>?@ABCDEFGHIJKLMNOPQRSTUVWXYZ[\\\\]^_`abcdefghijklmnopqrstuvwxyz{|}~\"");
    test("[a:null,b:123].toJson()", "{\"a\":null,\"b\":123}");
    test("class X { int i = 3; X x = null }; new X().toJson()", "{\"i\":3,\"x\":null}");
    test("class X { int i = 3; Y y = new Y() }; class Y { X x = null }; new X().toJson()", "{\"i\":3,\"y\":{\"x\":null}}");
    test("def x = 'café'; x.toJson().fromJson() == x", true);
    testError("def nan = 0.0D/0.0D; nan.toJson()", "cannot encode double value");
    testError("def infinity = 1.0D/0.0D; infinity.toJson()", "cannot encode double value");
    testError("def infinity = -1.0D/0.0D; infinity.toJson()", "cannot encode double value");
    test("class X { byte i = 200 }; new X().toJson()", "{\"i\":200}" );
    test("def x = -" + Integer.MAX_VALUE + " - 1; x.toJson()", "" + Integer.MIN_VALUE);
    test("int x = -" + Integer.MAX_VALUE + " - 1; x.toJson()", "" + Integer.MIN_VALUE);
    test("def x = -" + Long.MAX_VALUE + "L - 1; x.toJson()", "" + Long.MIN_VALUE);
    test("long x = -" + Long.MAX_VALUE + "L - 1; x.toJson()", "" + Long.MIN_VALUE);
    testError("class X { List t = [{ -> 3 }] }; new X().toJson()", "not supported for type function");
    testError("def l = [{ -> 3 }]; l.toJson()", "not supported for type function");
    testError("double d = 1.0D / 0.0D; d.toJson()", "cannot encode double value");
    testError("double d = 0.0D / 0.0D; d.toJson()", "cannot encode double value");
    testError("double d = -1.0D / 0.0D; d.toJson()", "cannot encode double value");
    testError("double d = -0.0D / 0.0D; d.toJson()", "cannot encode double value");
    testError("class X { double d = 1.0D / 0.0D }; new X().toJson()", "cannot encode double value");
    testError("class X { double d = 0.0D / 0.0D }; new X().toJson()", "cannot encode double value");
    testError("class X { double d = -1.0D / 0.0D }; new X().toJson()", "cannot encode double value");
    testError("class X { double d = -0.0D / 0.0D }; new X().toJson()", "cannot encode double value");
    test("-0.0D.toJson()", "-0.0");
  }

  @Test public void fromJson() {
    test("'\"\\\\/\"'.fromJson()", "/");
    test("'\"\\\\t\"'.fromJson()", "\t");
    testError("'\"\\\\q\"'.fromJson()", "illegal escape sequence");
    test("\"[1]\".fromJson()", Utils.listOf(1));
    test("'\"\\\\\\\\\"'.fromJson()", "\\");
    test("'\"\\\\\"\"'.fromJson()", "\"");
    testError("'\"'.fromJson()", "unterminated string");
    test("'\"a\"'.fromJson()", "a");
    test("'0.0'.fromJson()", "#0.0");
    test("'-0.0'.fromJson()", "#-0.0");
    test("'1'.fromJson()", 1);
    test("'1.2'.fromJson()", "#1.2");
    test("'-1.2'.fromJson()", "#-1.2");
    test("' -1.2 '.fromJson()", "#-1.2");
    testError("'-'.fromJson()", "end of json reading negative number");
    test("'-1'.fromJson()", -1);
    test("'" + Integer.MAX_VALUE + "'.fromJson()", Integer.MAX_VALUE);
    test("'" + Long.MAX_VALUE + "'.fromJson()", Long.MAX_VALUE);
    test("'-" + Long.MAX_VALUE + "'.fromJson()", -Long.MAX_VALUE);
    test("'" + Long.MAX_VALUE + "1'.fromJson().toString()", "" + Long.MAX_VALUE + "1");
    test("'" + Long.MAX_VALUE + "1'.fromJson()", "#" + Long.MAX_VALUE + "1");
    test("'-" + Long.MAX_VALUE + "1'.fromJson().toString()", "-" + Long.MAX_VALUE + "1");
    test("'-" + Long.MAX_VALUE + "1'.fromJson()", "#-" + Long.MAX_VALUE + "1");
    test("'-1.23456e7'.fromJson()", "#-1.23456e7");
    testError("'-1.234e56e7'.fromJson()", "illegally formatted number");
    test("'null'.fromJson()", null);
    test("'true'.fromJson()", true);
    test("'false'.fromJson()", false);
    test("'\"\"'.fromJson()", "");
    test("'\"abc\"'.fromJson()", "abc");
    test("'\"ab\\nc\"'.fromJson()", "ab\nc");
    test("'[]'.fromJson()", Utils.listOf());
    test("'[1.2,2.3,-1.234,4]'.fromJson()", Utils.listOf(new BigDecimal("1.2"), new BigDecimal("2.3"), new BigDecimal("-1.234"), 4));
    test("'[null]'.fromJson()", new ArrayList() {{ add(null); }});
    test("'[\"a\",\"b\",\"c\"]'.fromJson()", Utils.listOf("a", "b", "c"));
    test("'{\"a\":[1,2,3],\"b\":2,\"c\":{\"x\":1234}}'.fromJson()", Utils.mapOf("a", Utils.listOf(1, 2, 3), "b", 2, "c", Utils.mapOf("x", 1234)));
    test("'{\"a\":[1,[4,5,6,[2]],3],\"b\":2,\"c\":{\"x\":1234}}'.fromJson()", Utils.mapOf("a", Utils.listOf(1, Utils.listOf(4,5,6,Utils.listOf(2)), 3), "b", 2, "c", Utils.mapOf("x", 1234)));
    test("' 1'.fromJson()", 1);
    test("'1 '.fromJson()", 1);
    testError("' -'.fromJson()", "end of json reading negative number");
    test("' -1 '.fromJson()", -1);
    test("' " + Long.MAX_VALUE + " '.fromJson()", Long.MAX_VALUE);
    test("' -" + Long.MAX_VALUE + " '.fromJson()", -Long.MAX_VALUE);
    test("' " + Long.MAX_VALUE + "1 '.fromJson().toString()", "" + Long.MAX_VALUE + "1");
    test("' " + Long.MAX_VALUE + "1 '.fromJson()", "#" + Long.MAX_VALUE + "1");
    test("' -" + Long.MAX_VALUE + "1 '.fromJson().toString()", "-" + Long.MAX_VALUE + "1");
    test("' -" + Long.MAX_VALUE + "1 '.fromJson()", "#-" + Long.MAX_VALUE + "1");
    test("' -1.23456e7'.fromJson()", "#-1.23456e7");
    testError("'-1.234e56e7 '.fromJson()", "illegally formatted number");
    test("' null'.fromJson()", null);
    test("'null '.fromJson()", null);
    test("' true'.fromJson()", true);
    test("' false '.fromJson()", false);
    test("' \"\" '.fromJson()", "");
    test("' \"abc\" '.fromJson()", "abc");
    test("'\"ab\\nc\" '.fromJson()", "ab\nc");
    test("'[ ]'.fromJson()", Utils.listOf());
    test("'[ ] '.fromJson()", Utils.listOf());
    test("' [] '.fromJson()", Utils.listOf());
    test("' {} '.fromJson()", Utils.mapOf());
    test("' { } '.fromJson()", Utils.mapOf());
    test("' [1.2 , 2.3,-1.234 , 4 ] '.fromJson()", Utils.listOf(new BigDecimal("1.2"), new BigDecimal("2.3"), new BigDecimal("-1.234"), 4));
    test("'[ null]'.fromJson()", new ArrayList() {{ add(null); }});
    test("'[\"a\", \"b\",\"c\"]'.fromJson()", Utils.listOf("a", "b", "c"));
    test("' { \"a\" : [1 , 2, 3 ] , \"b\" :2 , \"c\": { \"x\":1234 } } '.fromJson()", Utils.mapOf("a", Utils.listOf(1, 2, 3), "b", 2, "c", Utils.mapOf("x", 1234)));
    testError("' { \"a\" : [1 , 2, 3 ] , \"b\" :2 , \"a\": { \"x\":1234 } } '.fromJson()", "duplicate field");
    test("'\"\\\\u0001\"'.fromJson().toJson()", "\"\\u0001\"");
    test("def s = 0x5c.asChar(); s.toJson().fromJson() == s", true);
    test("def s = 127.map{ it.asChar() }.join(); s.toJson().fromJson() == s", true);
    test("0.00001D.toJson().fromJson()", "#0.000010");
    test("'1E+5'.fromJson()", "#1E+5");
    test("'1E-5'.fromJson()", "#1E-5");
    test("('\\n'+'y'*1030).toJson().fromJson()", "\n" + Utils.repeat("y", 1030));
    testError("'\"\\\\u12'.fromJson()", "missing digits");
    testError("def x = '{\"a\":123}xxx'; x.fromJson()", "extra data");
    testError("'{\"a\":null,\"a\":1}'.fromJson()", "duplicate field");
    test("'" + Integer.MIN_VALUE + "'.fromJson()", Integer.MIN_VALUE);
    test("'" + Integer.MAX_VALUE + "'.fromJson()", Integer.MAX_VALUE);
    test("'" + Long.MIN_VALUE + "'.fromJson()", Long.MIN_VALUE);
    test("'" + Long.MAX_VALUE + "'.fromJson()", Long.MAX_VALUE);
    test("'0E0'.fromJson()", "#0");
    testError("'00E0'.fromJson()", "malformed number");
    test("'-0E0'.fromJson()", "#0");
    test("'-0E-0'.fromJson()", "#0");
    test("'0E-0'.fromJson()", "#0");
    test("'0E-1'.fromJson()", "#0.0");
    test("'0E+1'.fromJson()", "#0E+1");
    test("'0E1'.fromJson()", "#0E1");
    testError("'01'.fromJson()", "malformed number (leading 0)");
    testError("'-01'.fromJson()", "malformed number (leading 0)");
    testError("'.5'.fromJson()", "unexpected character");
    testError("'-.5'.fromJson()", "unexpected character");
    testError("'1.'.fromJson()", "malformed number");
    testError("'-1.'.fromJson()", "malformed number");
    testError("'1E'.fromJson()", "malformed number");
    testError("'-1E'.fromJson()", "malformed number");
    testError("'[01]'.fromJson()", "malformed number");
    testError("'[-01]'.fromJson()", "malformed number");
    testError("'[.5]'.fromJson()", "unexpected character");
    testError("'[-.5]'.fromJson()", "unexpected character");
    testError("'[1.]'.fromJson()", "malformed number");
    testError("'[-1.]'.fromJson()", "malformed number");
    testError("class X { double d }; X.fromJson('{\"d\":01}')", "malformed number");
    testError("class X { double d }; X.fromJson('{\"d\":-01}')", "malformed number");
    testError("class X { double d }; X.fromJson('{\"d\":.5}')", "unexpected character");
    testError("class X { double d }; X.fromJson('{\"d\":-.5}')", "unexpected character");
    testError("class X { double d }; X.fromJson('{\"d\":1.}')", "malformed number");
    testError("class X { double d }; X.fromJson('{\"d\":-1.}')", "malformed number");
    test("class X { double d }; X.fromJson('{\"d\":-0}').toString()", "[d:-0.0]");
    test("class X { double d }; X.fromJson('{\"d\":-0.0}').toString()", "[d:-0.0]");
    testError("''.fromJson()", "empty json string");
    testError("'1.e3'.fromJson()", "malformed number");
    testError("'{\"a\":null,\"a\":1}'.fromJson()", "duplicate field 'a'");
  }

  @Test public void classFromJson() {
    useAsyncDecorator = false;
    test("class X { byte i; }; X.fromJson('{\"i\":3}').i", (byte)3);
    testError("class X { byte i; }; X.fromJson('{\"i\":333}').i", "does not fit");
    test("class X { int i; }; X.fromJson('{\"i\":3}').i", 3);
    test("class X { int i; long j }; X x = X.fromJson('{\"i\":3,\"j\":4}'); x.i + x.j", 7L);
    test("class X { int i; long j }; X x = X.fromJson('{\"i\":3 , \"j\" : 4 }'); x.i + x.j", 7L);
    testError("class X { int i }; X.fromJson('{\"i\":3,\"i\":4}').i", "appears multiple times");
    testError("class X { int i; long j }; X.fromJson('{\"i\":3,\"j\":5,\"i\":4}').i", "field 'i'");
    testError("class X { int i; X x }; X.fromJson('{\"i\":3}').i", "missing mandatory field(s): x");
    test("class X { int i; Y yval }; class Y { String s }; X.fromJson('{\"i\":3,\"yval\":{\"s\":\"abc\"}}').yval.s", "abc");
    testError("class X { int i; Y yval }; class Y { String s }; X.fromJson('{\"i\":3,\"yval\":{\"s\":\"abc\"},\"i\":4}').yval.s", "appears multiple times");
    test("class X { int i; long j; String s; double d; Decimal dd; boolean b1; boolean b2; Map m; List l }; X.fromJson('''{'l':[1,2,3],'m':{'a':123,'b':4},'b2':false,'b1':true,'dd':1.234,'d':3.456,'s':'abc','j':123456789123456789,'i':-1234}''' =~ s/'/\"/rg).toString()", "[i:-1234, j:123456789123456789, s:'abc', d:3.456, dd:1.234, b1:true, b2:false, m:[a:123, b:4], l:[1, 2, 3]]");
    testError("class X { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36,i37,i38,i39,i40 }\n" +
              "X.fromJson('''{'i1':1,'i2':2,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':1,'i33':1,'i34':1,'i35':1,'i37':1,'i38':1,'i39':1}''' =~ s/'/\"/rg)",
              "missing mandatory field(s): i36,i40");
    test("class X { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36=36,i37,i38,i39,i40=40 }\n" +
         "X.fromJson('''{'i1':1,'i2':2,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':1,'i33':1,'i34':1,'i35':1,'i37':1,'i38':1,'i39':1}''' =~ s/'/\"/rg).i36",
         36);
    testError("class X { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36,i37,i38,i39,i40 }\n" +
              "X.fromJson('''{'i1':1,'i2':2,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i33':1,'i34':1,'i35':1,'i37':1,'i38':1,'i39':1}''' =~ s/'/\"/rg)",
              "missing mandatory field(s): i32");
    test("class X { int i; Y y }; class Y { Map m }; X.fromJson('{\"i\":3,\"y\":{\"m\":null}}').i", 3);
    test("class X { int i; int j }; class Y extends X { Map m }; Y.fromJson('{\"i\":3,\"j\":4,\"m\":null}').i", 3);
    test("class X { int i; Y y }; class Y { List a }; X.fromJson('{\"i\":3,\"y\":{\"a\":null}}').i", 3);
    test("class X { int i; X x }; X.fromJson('{\"i\":3,\"x\":null}').i", 3);
    test("class X { int i; String x }; X.fromJson('{\"i\":3,\"x\":null}').i", 3);
    test("class X { int i; String x }; X.fromJson('{\"i\":3,\"x\":null}').x", null);
    test("class X { int i; Decimal x }; X.fromJson('{\"i\":3,\"x\":null}').i", 3);
    test("class X { int i; Decimal x }; X.fromJson('{\"i\":3,\"x\":null}').x", null);
    testError("class X { int i; int x }; X.fromJson('{\"i\":3,\"x\":null}').i", "integer value cannot be null");
    testError("class X { int i; long x }; X.fromJson('{\"i\":3,\"x\":null}').i", "long value cannot be null");
    testError("class X { int i; double x }; X.fromJson('{\"i\":3,\"x\":null}').i", "double value cannot be null");
    test("class X { int i; X x = null }; X.fromJson('{\"i\":3}').i", 3);
    test("class X { int i; }; X.fromJson('null')", null);
    test("class X { int i; X x = sleep(0,null) }; X.fromJson('{\"i\":3}').i", 3);
    test("class X { int i; String x }; def f = X.fromJson; f('{\"i\":3,\"x\":null}').i", 3);
    test("class X { int i; List x }; def f = X.fromJson; f('{\"i\":3,\"x\":[]}').x", Utils.listOf());
    test("class X { int i; int[] x }; def f = X.fromJson; f('{\"i\":3,\"x\":[]}').x", new int[0]);
    test("class X { int i; int[] x }; def f = X.fromJson; f('{\"i\":3,\"x\":[1,2,3]}').x", new int[]{1,2,3});
    test("class X { int i; int[][] x }; def f = X.fromJson; f('{\"i\":3,\"x\":[[1],[2],[3]]}').x", new int[][]{new int[]{1},new int[]{2},new int[]{3}});
    test("class Y { int i }; class X { int i; Y[] y }; def f = X.fromJson; f('{\"i\":3,\"y\":[{\"i\":1},{\"i\":2},{\"i\":3}]}').y.size()", 3);

    // Test with fields that map to same hashCode:
    test("class X { int Aa; String BB }; X.fromJson('{\"Aa\":3,\"BB\":null}').Aa", 3);
    test("class X { int Aa; String BB }; def x = X.fromJson('{\"Aa\":3,\"BB\":\"xxx\"}'); x.BB + x.Aa", "xxx3");
    test("class X { int i1=1,i2=1,i3=1,i4=1,i5=1,i6=1,i7=1,i8=1,i9=1,i10=1,i11=1,i12=1,i13=1,i14=1,i15=1,i16=1,i17=1,i18=1,i19=1,i20=1,i21=1,i22=1,i23=1,i24=1,i25=1,i26=1,i27=1,i28=1,i29=1,i30=1,i31=1,i32=1,i33=1,i34=1,i35=1,i36=1,i37=1,i38=1,i39=1,i40=1,\n" +
         "i41=1,i42=1,i43=1,i44=1,i45=1,i46=1,i47=1,i48=1,i49=1,i50=1,i51=1,i52=1,i53=1,i54=1,i55=1,i56=1,i57=1,i58=1,i59=1,i60=1,i61=1,i62=1,i63=1,i64=1; int[] arr = [1,2,3] }\n" +
         "def x = new X(); def json = x.toJson(); def y = X.fromJson(json); x.arr", new int[]{1,2,3});
    
    testError("class X { int i }; X.fromJson('{\"i\":1} junk').toString()", "unexpected extra json data");
    test("class X { int i = '123'.fromJson(); int j }; X.fromJson('{\"j\":3}').toString()", "[i:123, j:3]");
    testError("class X { int i; long l; double d; Decimal dec; int[] arr }; X.fromJson('{\"i\":,\"l\":,\"d\":,\"dec\":,\"arr\":[,,]}').toString()","missing digits");
    testError("class X { int i; long l; double d; Decimal dec; int[] arr }; X.fromJson('{\"i\":123,\"l\":,\"d\":,\"dec\":,\"arr\":[,,]}').toString()","missing digits");
    testError("class X { int i; long l; double d; Decimal dec; int[] arr }; X.fromJson('{\"i\":123,\"l\":,\"d\":1.233,\"dec\":,\"arr\":[,,]}').toString()","missing digits");
    testError("class X { int i; long l; double d; Decimal dec; int[] arr }; X.fromJson('{\"i\":123,\"l\":,\"d\":1.233,\"dec\":1.2,\"arr\":[,,]}').toString()","missing digits");
    
    test("class Inner { int x; int y = '[1,2,3]'.fromJson().size() }\n" +
         "class Outer { Inner inner; int z }\n" +
         "def obj = Outer.fromJson('{\"inner\":{\"x\":1},\"z\":5}')\n" +
         "die unless obj instanceof Outer\n" +
         "obj.toString()", "[inner:[x:1, y:3], z:5]");
    
    testError("class Q { int q }\n" +
         "class Inner { int x; Q y = Q.fromJson('{\"q\":1},\"z\":42}') }\n" +
         "class Outer { Inner inner; int z }\n" +
         "Outer.fromJson('{\"inner\":{\"x\":1},\"z\":5}')\n","unexpected extra json data");

    test("class Q { int q }\n" +
         "class Inner { int x; Q y = Q.fromJson('{\"q\":1}') }\n" +
         "class Outer { Inner inner; int z }\n" +
         "Outer.fromJson('{\"inner\":{\"x\":1},\"z\":5}').toString()\n", "[inner:[x:1, y:[q:1]], z:5]");
    
    test("class X { int i }; X.fromJson('{\"i\":-2147483648}').toString()", "[i:-2147483648]");
    test("class X { long i }; X.fromJson('{\"i\":-9223372036854775808}').toString()", "[i:-9223372036854775808]");
    testError("class X { String a }; X.fromJson('{\"a\":null,\"a\":\"abc\"}').toString()", "appears multiple times");
  }

  @Test public void fromJsonMissingFields() {
    useAsyncDecorator = false;
    test("class X { int i; int j = 2 }; X.fromJson('{\"i\":3}').j", 2);
    test("class X { int i; int j = 2 }; X.fromJson('{\"i\":3}').i", 3);
    test("class X { int i1,i2,i3=4,i4; int j = 2 }; X.fromJson('{\"i1\":3,\"i2\":4,\"i4\":5}').i3", 4);
    test("class X { int i = 1; int j = 2 }; X.fromJson('{\"i\":3}').j", 2);
    test("class X { int i = 1; int j = 2 }; X.fromJson('{\"j\":3}').i", 1);
    test("class X { int i; int j = 2 }; class Y extends X { int k = 4; Map m }; Y.fromJson('{\"i\":3,\"m\":null}').j", 2);
    test("class X { int i; int j = 2 }; class Y extends X { int k = 4; Map m }; Y.fromJson('{\"i\":3,\"m\":null}').k", 4);
    test("class X { int i; int j =2 }; class Y extends X { Map m }; Y.fromJson('{\"i\":3,\"m\":null}').j", 2);
    test("class X { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36=7,i37,i38,i39,i40,\n" +
         "i41,i42,i43,i44,i45,i46,i47,i48,i49,i50,i51,i52,i53,i54,i55,i56,i57,i58,i59,i60,i61,i62,i63,i64,i65,i66,i67,i68,i69,i70,i71,i72,i73,i74,i75,i76,i77,i78,i79,i80 }\n" +
         "X.fromJson('''{'i1':1,'i2':2,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,\n" +
         "'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':32,'i33':1,'i34':1,'i35':1,'i36':36,'i37':1,'i38':1,'i39':1,\n" +
         "'i40':1,'i41':1,'i42':2,'i43':3,'i44':4,'i45':5,'i46':6,'i47':7,'i48':8,'i49':9,'i50':10,'i51':11,'i52':12,'i53':13,'i54':14,'i55':15,'i56':16,'i57':17,'i58':18,'i59':19,\n" +
         "'i60':1,'i61':1,'i62':2,'i63':3,'i64':4,'i65':5,'i66':6,'i67':7,'i68':8,'i69':9,'i70':10,'i71':11,'i72':12,'i73':13,'i74':14,'i75':15,'i76':16,'i77':17,'i78':18,'i79':19,'i80':1}''' =~ s/'/\"/rg).i32", 32);
    test("class X { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36=7,i37,i38,i39,i40,\n" +
         "i41,i42,i43,i44,i45,i46,i47,i48,i49,i50,i51,i52,i53,i54,i55,i56,i57,i58,i59,i60,i61,i62,i63,i64,i65,i66,i67,i68,i69,i70,i71,i72,i73,i74,i75,i76,i77,i78,i79,i80 }\n" +
         "X.fromJson('''{'i1':1,'i2':2,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,\n" +
         "'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':32,'i33':1,'i34':1,'i35':1,'i37':1,'i38':1,'i39':1,\n" +
         "'i40':1,'i41':1,'i42':2,'i43':3,'i44':4,'i45':5,'i46':6,'i47':7,'i48':8,'i49':9,'i50':10,'i51':11,'i52':12,'i53':13,'i54':14,'i55':15,'i56':16,'i57':17,'i58':18,'i59':19,\n" +
         "'i60':1,'i61':1,'i62':2,'i63':3,'i64':4,'i65':5,'i66':6,'i67':7,'i68':8,'i69':9,'i70':10,'i71':11,'i72':12,'i73':13,'i74':14,'i75':15,'i76':16,'i77':17,'i78':18,'i79':19,'i80':1}''' =~ s/'/\"/rg).i32", 32);
    testError("class X { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36,i37,i38,i39,i40 }\n" +
              "X.fromJson('''{'i1':1,'i2':2,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':1,'i33':1,'i34':1,'i35':1,'i37':1,'i38':1,'i39':1}''' =~ s/'/\"/rg).i32", "missing mandatory field");
    test("class X { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36=7,i37,i38,i39,i40,\n" +
         "i41,i42,i43,i44,i45,i46,i47,i48,i49,i50,i51,i52,i53,i54,i55,i56,i57,i58,i59,i60,i61,i62,i63,i64,i65,i66,i67,i68,i69,i70,i71,i72,i73,i74,i75,i76,i77,i78,i79,i80 }\n" +
         "class Y extends X { long j1,j2 }\n" +
         "Y.fromJson('''{'j1':12,'j2':13,'i1':1,'i2':2,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,\n" +
         "'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':32,'i33':1,'i34':1,'i35':1,'i36':36,'i37':1,'i38':1,'i39':1,\n" +
         "'i40':1,'i41':1,'i42':2,'i43':3,'i44':4,'i45':5,'i46':6,'i47':7,'i48':8,'i49':9,'i50':10,'i51':11,'i52':12,'i53':13,'i54':14,'i55':15,'i56':16,'i57':17,'i58':18,'i59':19,\n" +
         "'i60':1,'i61':1,'i62':2,'i63':3,'i64':4,'i65':5,'i66':6,'i67':7,'i68':8,'i69':9,'i70':10,'i71':11,'i72':12,'i73':13,'i74':14,'i75':15,'i76':16,'i77':17,'i78':18,'i79':19,'i80':1}''' =~ s/'/\"/rg).i32", 32);
    testError("class X { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36=7,i37,i38,i39,i40,\n" +
              "i41,i42,i43,i44,i45,i46,i47,i48,i49,i50,i51,i52,i53,i54,i55,i56,i57,i58,i59,i60,i61,i62,i63,i64,i65,i66,i67,i68,i69,i70,i71,i72,i73,i74,i75,i76,i77,i78,i79,i80 }\n" +
              "class Y extends X { long j1,j2 }\n" +
              "Y.fromJson('''{'i1':1,'i2':2,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,\n" +
              "'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':32,'i33':1,'i34':1,'i35':1,'i37':1,'i38':1,'i39':1,\n" +
              "'i40':1,'i41':1,'i42':2,'i43':3,'i44':4,'i45':5,'i46':6,'i47':7,'i48':8,'i49':9,'i50':10,'i51':11,'i52':12,'i53':13,'i54':14,'i55':15,'i56':16,'i57':17,'i58':18,'i59':19,\n" +
              "'i60':1,'i61':1,'i62':2,'i63':3,'i64':4,'i65':5,'i66':6,'i67':7,'i68':8,'i69':9,'i70':10,'i71':11,'i72':12,'i73':13,'i74':14,'i75':15,'i76':16,'i77':17,'i78':18,'i79':19,'i80':1}''' =~ s/'/\"/rg).i32",
              "missing mandatory field(s): j1,j2");
    testError("class X { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36=7,i37,i38,i39,i40,\n" +
              "i41,i42,i43,i44,i45,i46,i47,i48,i49,i50,i51,i52,i53,i54,i55,i56,i57,i58,i59,i60,i61,i62,i63,i64,i65,i66,i67,i68,i69,i70,i71,i72,i73,i74,i75,i76,i77,i78,i79,i80 }\n" +
              "class Y extends X { long j1,j2 }\n" +
              "Y.fromJson('''{'i1':1,'i2':2,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,\n" +
              "'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':32,'i33':1,'i34':1,'i35':1,'i37':1,'i38':1,'i39':1,\n" +
              "'i40':1,'i41':1,'i42':2,'i43':3,'i44':4,'i45':5,'i46':6,'i47':7,'i48':8,'i49':9,'i50':10,'i51':11,'i52':12,'i53':13,'i54':14,'i55':15,'i56':16,'i57':17,'i58':18,'i59':19,\n" +
              "'i60':1,'i61':1,'i62':2,'i63':3,'i64':4,'i65':5,'i66':6,'i67':7,'i68':8,'i69':9,'i70':10,'i71':11,'i72':12,'i73':13,'i74':14,'i75':15,'i76':16,'i77':17,'i78':18,'i79':19,'i80':1}''' =~ s/'/\"/rg).i32",
              "missing mandatory field(s): i3");
    testError("class X { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36=7,i37,i38,i39,i40,\n" +
              "i41,i42,i43,i44,i45,i46,i47,i48,i49,i50,i51,i52,i53,i54,i55,i56,i57,i58,i59,i60,i61,i62,i63,i64,i65,i66,i67,i68,i69,i70,i71,i72,i73,i74,i75,i76,i77,i78,i79,i80 }\n" +
              "class Y extends X { long j1,j2 }\n" +
              "Y.fromJson('''{'i1':1,'i2':2,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,\n" +
              "'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':32,'i33':1,'i34':1,'i35':1,'i37':1,'i38':1,'i39':1,\n" +
              "'i40':1,'i41':1,'i42':2,'i43':3,'i44':4,'i45':5,'i46':6,'i47':7,'i48':8,'i49':9,'i50':10,'i51':11,'i52':12,'i53':13,'i54':14,'i55':15,'i56':16,'i57':17,'i58':18,'i59':19,\n" +
              "'i60':1,'i61':1,'i62':2,'i63':3,'i64':4,'i65':5,'i66':6,'i66':6,'i67':7,'i68':8,'i69':9,'i70':10,'i71':11,'i72':12,'i73':13,'i74':14,'i75':15,'i76':16,'i77':17,'i78':18,'i79':19,'i80':1}''' =~ s/'/\"/rg).i32",
              "multiple times");
    testError("class X { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36=7,i37,i38,i39,i40,\n" +
              "i41,i42,i43,i44,i45,i46,i47,i48,i49,i50,i51,i52,i53,i54,i55,i56,i57,i58,i59,i60,i61,i62,i63,i64,i65,i66,i67,i68,i69,i70,i71,i72,i73,i74,i75,i76,i77,i78,i79,i80 }\n" +
              "class Y extends X { long j1,j2 }\n" +
              "Y.fromJson('''{'i1':1,'i2':2,'i3':3,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,\n" +
              "'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':32,'i33':1,'i34':1,'i35':1,'i37':1,'i38':1,'i39':1,\n" +
              "'i40':1,'i41':1,'i42':2,'i43':3,'i44':4,'i45':5,'i46':6,'i47':7,'i48':8,'i49':9,'i50':10,'i51':11,'i52':12,'i53':13,'i54':14,'i55':15,'i56':16,'i57':17,'i58':18,'i59':19,\n" +
              "'i60':1,'i61':1,'i62':2,'i63':3,'i64':4,'i65':5,'i66':6,'i67':7,'i68':8,'i69':9,'i70':10,'i71':11,'i72':12,'i73':13,'i74':14,'i75':15,'i76':16,'i77':17,'i78':18,'i79':19,'i80':1}''' =~ s/'/\"/rg).i32",
              "multiple times");
    testError("class X { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36,i37,i38,i39,i40 }\n" +
              "class Y extends X { long j1,j2 }\n" +
              "Y.fromJson('''{'j1':1,'i1':1,'i2':2,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':1,'i33':1,'i34':1,'i35':1,'i36':1,'i37':1,'i38':1,'i39':1,'i40':1}''' =~ s/'/\"/rg).i32", "missing mandatory field");


    test("class Y { long j1,j2 }\n" +
         "class X extends Y { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36=7,i37,i38,i39,i40,\n" +
         "i41,i42,i43,i44,i45,i46,i47,i48,i49,i50,i51,i52,i53,i54,i55,i56,i57,i58,i59,i60,i61,i62,i63,i64,i65,i66,i67,i68,i69,i70,i71,i72,i73,i74,i75,i76,i77,i78,i79,i80 }\n" +
         "X.fromJson('''{'j1':12,'j2':13,'i1':1,'i2':2,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,\n" +
         "'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':32,'i33':1,'i34':1,'i35':1,'i36':36,'i37':1,'i38':1,'i39':1,\n" +
         "'i40':1,'i41':1,'i42':2,'i43':3,'i44':4,'i45':5,'i46':6,'i47':7,'i48':8,'i49':9,'i50':10,'i51':11,'i52':12,'i53':13,'i54':14,'i55':15,'i56':16,'i57':17,'i58':18,'i59':19,\n" +
         "'i60':1,'i61':1,'i62':2,'i63':3,'i64':4,'i65':5,'i66':6,'i67':7,'i68':8,'i69':9,'i70':10,'i71':11,'i72':12,'i73':13,'i74':14,'i75':15,'i76':16,'i77':17,'i78':18,'i79':19,'i80':1}''' =~ s/'/\"/rg).i32", 32);
    testError("class Y { long j1,j2 }\n" +
              "class X extends Y { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36=7,i37,i38,i39,i40,\n" +
              "i41,i42,i43,i44,i45,i46,i47,i48,i49,i50,i51,i52,i53,i54,i55,i56,i57,i58,i59,i60,i61,i62,i63,i64,i65,i66,i67,i68,i69,i70,i71,i72,i73,i74,i75,i76,i77,i78,i79,i80 }\n" +
              "X.fromJson('''{'i1':1,'i2':2,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,\n" +
              "'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':32,'i33':1,'i34':1,'i35':1,'i37':1,'i38':1,'i39':1,\n" +
              "'i40':1,'i41':1,'i42':2,'i43':3,'i44':4,'i45':5,'i46':6,'i47':7,'i48':8,'i49':9,'i50':10,'i51':11,'i52':12,'i53':13,'i54':14,'i55':15,'i56':16,'i57':17,'i58':18,'i59':19,\n" +
              "'i60':1,'i61':1,'i62':2,'i63':3,'i64':4,'i65':5,'i66':6,'i67':7,'i68':8,'i69':9,'i70':10,'i71':11,'i72':12,'i73':13,'i74':14,'i75':15,'i76':16,'i77':17,'i78':18,'i79':19,'i80':1}''' =~ s/'/\"/rg).i32",
              "missing mandatory field(s): j1,j2");
    testError("class Y { long j1,j2 }\n" +
              "class X extends Y { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36=7,i37,i38,i39,i40,\n" +
              "i41,i42,i43,i44,i45,i46,i47,i48,i49,i50,i51,i52,i53,i54,i55,i56,i57,i58,i59,i60,i61,i62,i63,i64,i65,i66,i67,i68,i69,i70,i71,i72,i73,i74,i75,i76,i77,i78,i79,i80 }\n" +
              "X.fromJson('''{'i1':1,'i2':2,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,\n" +
              "'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':32,'i33':1,'i34':1,'i35':1,'i37':1,'i38':1,'i39':1,\n" +
              "'i40':1,'i41':1,'i42':2,'i43':3,'i44':4,'i45':5,'i46':6,'i47':7,'i48':8,'i49':9,'i50':10,'i51':11,'i52':12,'i53':13,'i54':14,'i55':15,'i56':16,'i57':17,'i58':18,'i59':19,\n" +
              "'i60':1,'i61':1,'i62':2,'i63':3,'i64':4,'i65':5,'i66':6,'i67':7,'i68':8,'i69':9,'i70':10,'i71':11,'i72':12,'i73':13,'i74':14,'i75':15,'i76':16,'i77':17,'i78':18,'i79':19,'i80':1}''' =~ s/'/\"/rg).i32",
              "missing mandatory field(s): j1,j2,i3");
    testError("class Y { long j1,j2 }\n" +
              "class X extends Y { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36=7,i37,i38,i39,i40,\n" +
              "i41,i42,i43,i44,i45,i46,i47,i48,i49,i50,i51,i52,i53,i54,i55,i56,i57,i58,i59,i60,i61,i62,i63,i64,i65,i66,i67,i68,i69,i70,i71,i72,i73,i74,i75,i76,i77,i78,i79,i80 }\n" +
              "X.fromJson('''{'i1':1,'i2':2,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,\n" +
              "'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':32,'i33':1,'i34':1,'i35':1,'i37':1,'i38':1,'i39':1,\n" +
              "'i40':1,'i41':1,'i42':2,'i43':3,'i44':4,'i45':5,'i46':6,'i47':7,'i48':8,'i49':9,'i50':10,'i51':11,'i52':12,'i53':13,'i54':14,'i55':15,'i56':16,'i57':17,'i58':18,'i59':19,\n" +
              "'i60':1,'i61':1,'i62':2,'i63':3,'i64':4,'i65':5,'i66':6,'i66':6,'i67':7,'i68':8,'i69':9,'i70':10,'i71':11,'i72':12,'i73':13,'i74':14,'i75':15,'i76':16,'i77':17,'i78':18,'i79':19,'i80':1}''' =~ s/'/\"/rg).i32",
              "multiple times");
    testError("class Y { long j1,j2 }\n" +
              "class X extends Y { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36=7,i37,i38,i39,i40,\n" +
              "i41,i42,i43,i44,i45,i46,i47,i48,i49,i50,i51,i52,i53,i54,i55,i56,i57,i58,i59,i60,i61,i62,i63,i64,i65,i66,i67,i68,i69,i70,i71,i72,i73,i74,i75,i76,i77,i78,i79,i80 }\n" +
              "X.fromJson('''{'i1':1,'i2':2,'i3':3,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,\n" +
              "'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':32,'i33':1,'i34':1,'i35':1,'i37':1,'i38':1,'i39':1,\n" +
              "'i40':1,'i41':1,'i42':2,'i43':3,'i44':4,'i45':5,'i46':6,'i47':7,'i48':8,'i49':9,'i50':10,'i51':11,'i52':12,'i53':13,'i54':14,'i55':15,'i56':16,'i57':17,'i58':18,'i59':19,\n" +
              "'i60':1,'i61':1,'i62':2,'i63':3,'i64':4,'i65':5,'i66':6,'i67':7,'i68':8,'i69':9,'i70':10,'i71':11,'i72':12,'i73':13,'i74':14,'i75':15,'i76':16,'i77':17,'i78':18,'i79':19,'i80':1}''' =~ s/'/\"/rg).i32",
              "multiple times");
    testError("class Y { long j1,j2 }\n" +
              "class X extends Y { int i1,i2,i3,i4,i5,i6,i7,i8,i9,i10,i11,i12,i13,i14,i15,i16,i17,i18,i19,i20,i21,i22,i23,i24,i25,i26,i27,i28,i29,i30,i31,i32,i33,i34,i35,i36,i37,i38,i39,i40 }\n" +
              "X.fromJson('''{'j1':1,'i1':1,'i2':2,'i3':3,'i4':4,'i5':5,'i6':6,'i7':7,'i8':8,'i9':9,'i10':10,'i11':11,'i12':12,'i13':13,'i14':14,'i15':15,'i16':16,'i17':17,'i18':18,'i19':19,'i20':1,'i21':1,'i22':1,'i23':1,'i24':1,'i25':1,'i26':1,'i27':1,'i28':1,'i29':1,'i30':1,'i31':1,'i32':1,'i33':1,'i34':1,'i35':1,'i36':1,'i37':1,'i38':1,'i39':1,'i40':1}''' =~ s/'/\"/rg).i32", "missing mandatory field");

    testError("class A { int a }\n" +
              "class B extends A { int b }\n" +
              "class C extends B { int c }\n" +
              "C.fromJson('{\"b\":2,\"c\":3}')\n", "missing mandatory field(s): a");
    
    testError("class A { int a }\n" +
              "class B extends A { int b }\n" +
              "class C extends B { int c }\n" +
              "C.fromJson('{\"a\":1,\"c\":3}')\n", "missing mandatory field(s): b");

    testError("class A { int a }\n" +
              "class B extends A { int b }\n" +
              "class C extends B { int c }\n" +
              "C.fromJson('{\"a\":1,\"b\":2}')\n", "missing mandatory field(s): c");
  }

  @Test public void arrayFieldsToJson() {
    test("class X { byte[] a = new byte[4] }; new X().toJson()", "{\"a\":[0,0,0,0]}");
    test("class X { byte[] a = new byte[4] }; def x = new X(); x.a[0] = 1; x.a[3] = 4; x.toJson()", "{\"a\":[1,0,0,4]}");
    test("class X { int[] a = new int[4] }; new X().toJson()", "{\"a\":[0,0,0,0]}");
    test("class X { int[] a = new int[4] }; def x = new X(); x.a[0] = 1; x.a[3] = 4; x.toJson()", "{\"a\":[1,0,0,4]}");
    test("class X { long[] a = new long[4] }; def x = new X(); x.a[0] = 1; x.a[3] = 4; x.toJson()", "{\"a\":[1,0,0,4]}");
    test("class X { int[][] a = new int[4][2] }; def x = new X(); x.a[0][1] = 1; x.a[3][0] = 4; x.toJson()", "{\"a\":[[0,1],[0,0],[0,0],[4,0]]}");
    test("class X { int[][] a = new int[4][] }; def x = new X(); x.a[0] = new int[3]; x.a[0][1] = 1; x.a[3] = new int[0]; x.a[1] = new int[1]; x.a[1][0] = 4; x.toJson()", "{\"a\":[[0,1,0],[4],null,[]]}");
    test("class X { long[] a = new long[4] }; new X().toJson()", "{\"a\":[0,0,0,0]}");
    test("class X { long[] a = new long[4] }; def x = new X(); x.a[0] = 1; x.a[3] = 4; x.toJson()", "{\"a\":[1,0,0,4]}");
    test("class X { long[] a = new long[4] }; def x = new X(); x.a[0] = 1; x.a[3] = 4; x.toJson()", "{\"a\":[1,0,0,4]}");
    test("class X { long[][] a = new long[4][2] }; def x = new X(); x.a[0][1] = 1; x.a[3][0] = 4; x.toJson()", "{\"a\":[[0,1],[0,0],[0,0],[4,0]]}");
    test("class X { long[][] a = new long[4][] }; def x = new X(); x.a[0] = new long[3]; x.a[0][1] = 1; x.a[3] = new long[0]; x.a[1] = new long[1]; x.a[1][0] = 4; x.toJson()", "{\"a\":[[0,1,0],[4],null,[]]}");
    test("class X { double[] a = new double[4] }; new X().toJson()", "{\"a\":[0.0,0.0,0.0,0.0]}");
    test("class X { double[] a = new double[4] }; def x = new X(); x.a[0] = 1; x.a[3] = 4; x.toJson()", "{\"a\":[1.0,0.0,0.0,4.0]}");
    test("class X { double[] a = new double[4] }; def x = new X(); x.a[0] = 1; x.a[3] = 4; x.toJson()", "{\"a\":[1.0,0.0,0.0,4.0]}");
    test("class X { double[][] a = new double[4][2] }; def x = new X(); x.a[0][1] = 1; x.a[3][0] = 4; x.toJson()", "{\"a\":[[0.0,1.0],[0.0,0.0],[0.0,0.0],[4.0,0.0]]}");
    test("class X { double[][] a = new double[4][] }; def x = new X(); x.a[0] = new double[3]; x.a[0][1] = 1; x.a[3] = new double[0]; x.a[1] = new double[1]; x.a[1][0] = 4; x.toJson()", "{\"a\":[[0.0,1.0,0.0],[4.0],null,[]]}");
    test("class X { Decimal[] a = new Decimal[4] }; new X().toJson()", "{\"a\":[null,null,null,null]}");
    test("class X { Decimal[] a = new Decimal[4] }; def x = new X(); x.a[0] = 1; x.a[3] = 4; x.toJson()", "{\"a\":[1,null,null,4]}");
    test("class X { Decimal[] a = new Decimal[4] }; def x = new X(); x.a[0] = 1; x.a[3] = 4; x.toJson()", "{\"a\":[1,null,null,4]}");
    test("class X { Decimal[][] a = new Decimal[4][2] }; def x = new X(); x.a[0][1] = 1; x.a[3][0] = 4; x.toJson()", "{\"a\":[[null,1],[null,null],[null,null],[4,null]]}");
    test("class X { Decimal[][] a = new Decimal[4][] }; def x = new X(); x.a[0] = new Decimal[3]; x.a[0][1] = 1; x.a[3] = new Decimal[0]; x.a[1] = new Decimal[1]; x.a[1][0] = 4; x.toJson()", "{\"a\":[[null,1,null],[4],null,[]]}");
    test("class X { String[] a = new String[4] }; new X().toJson()", "{\"a\":[null,null,null,null]}");
    test("class X { String[] a = new String[4] }; def x = new X(); x.a[0] = \"123\"; x.a[3] = \"abc\"; x.toJson()", "{\"a\":[\"123\",null,null,\"abc\"]}");
    test("class X { String[] a = new String[4] }; def x = new X(); x.a[0] = \"123\"; x.a[3] = \"abc\"; x.toJson()", "{\"a\":[\"123\",null,null,\"abc\"]}");
    test("class X { String[][] a = new String[4][2] }; def x = new X(); x.a[0][1] = \"123\"; x.a[3][0] = \"abc\"; x.toJson()", "{\"a\":[[null,\"123\"],[null,null],[null,null],[\"abc\",null]]}");
    test("class X { String[][] a = new String[4][] }; def x = new X(); x.a[0] = new String[3]; x.a[0][1] = \"123\"; x.a[3] = new String[0]; x.a[1] = new String[1]; x.a[1][0] = \"abc\"; x.toJson()", "{\"a\":[[null,\"123\",null],[\"abc\"],null,[]]}");
    test("class X { Object[] a = new Object[4] }; new X().toJson()", "{\"a\":[null,null,null,null]}");
    test("class X { Object[] a = new Object[4] }; def x = new X(); x.a[0] = \"123\"; x.a[3] = \"abc\"; x.toJson()", "{\"a\":[\"123\",null,null,\"abc\"]}");
    test("class X { Object[] a = new Object[4] }; def x = new X(); x.a[0] = \"123\"; x.a[3] = \"abc\"; x.toJson()", "{\"a\":[\"123\",null,null,\"abc\"]}");
    test("class X { Object[][] a = new Object[4][2] }; def x = new X(); x.a[0][1] = \"123\"; x.a[3][0] = \"abc\"; x.toJson()", "{\"a\":[[null,\"123\"],[null,null],[null,null],[\"abc\",null]]}");
    test("class X { Object[][] a = new Object[4][] }; def x = new X(); x.a[0] = new Object[3]; x.a[0][1] = \"123\"; x.a[3] = new Object[0]; x.a[1] = new Object[1]; x.a[1][0] = \"abc\"; x.toJson()", "{\"a\":[[null,\"123\",null],[\"abc\"],null,[]]}");
    test("class X { Object[][] a = new Object[4][] }; def x = new X(); x.a[0] = new String[3]; x.a[0][1] = \"123\"; x.a[3] = new Object[0]; x.a[1] = new String[1]; x.a[1][0] = \"abc\"; x.toJson()", "{\"a\":[[null,\"123\",null],[\"abc\"],null,[]]}");
    test("class X { Object[][] a = new Object[4][] }; def x = new X(); x.a[0] = new String[3]; x.a[0][1] = \"123\"; x.a[3] = new Decimal[0]; x.a[1] = new Decimal[1]; x.a[1][0] = 1234512345123451234L; x.toJson()", "{\"a\":[[null,\"123\",null],[1234512345123451234],null,[]]}");
  }

  @Test public void arrayFieldsFromJson() {
    useAsyncDecorator = false;
    test("class X { boolean[] a }; X.fromJson('{\"a\":[false,true,true]}').a", new boolean[]{false,true,true});
    test("class X { byte[] a }; X.fromJson('{\"a\":[1,2,3]}').a", new byte[]{1,2,3});
    test("class X { byte[] a }; X.fromJson('{\"a\":[]}').a", new byte[0]);
    test("class X { byte[] Aa,BB }; X.fromJson('{\"BB\":[1,2,3],\"Aa\":[4,5,6]}').Aa", new byte[]{4,5,6});
    test("class X { byte[] Aa,BB }; X.fromJson('{\"BB\":[1,2,3],\"Aa\":[4,5,6]}').BB", new byte[]{1,2,3});
    test("class X { byte[] a }; X.fromJson('{\"a\":null}').a", null);
    test("class X { int[] a }; X.fromJson('{\"a\":[1,2,3]}').a", new int[]{1,2,3});
    test("class X { int[] a }; X.fromJson('{\"a\":[]}').a", new int[0]);
    test("class X { int[] Aa,BB }; X.fromJson('{\"BB\":[1,2,3],\"Aa\":[4,5,6]}').Aa", new int[]{4,5,6});
    test("class X { int[] Aa,BB }; X.fromJson('{\"BB\":[1,2,3],\"Aa\":[4,5,6]}').BB", new int[]{1,2,3});
    test("class X { int[] a }; X.fromJson('{\"a\":null}').a", null);
    test("class X { long[] a }; X.fromJson('{\"a\":[1,2,3]}').a", new long[]{1,2,3});
    test("class X { double[] a }; X.fromJson('{\"a\":[1,2,3]}').a", new double[]{1,2,3});
    test("class X { Decimal[] a }; X.fromJson('{\"a\":[1,2,3]}').a", new BigDecimal[]{new BigDecimal("1"),new BigDecimal("2"),new BigDecimal("3")});
    test("class X { String[] a }; X.fromJson('{\"a\":[\"1\",\"2\"]}').a", new String[]{"1","2"});
    test("class X { Object[] a }; X.fromJson('{\"a\":[\"1\",\"2\"]}').a", new Object[]{"1","2"});
    test("class X { Object[] a }; X.fromJson('{\"a\":[1,\"2\"]}').a", new Object[]{1,"2"});
    test("class X { int[] a }; X.fromJson('{\"a\":[]}').a", new int[0]);
    test("class X { int[][] a }; X.fromJson('{\"a\":[[1],[2,3],[]]}').a.toString()", "[[1], [2, 3], []]");
    testError("class X { int[] a }; X.fromJson('{\"a\":[1,\"abc\",3]}').a", "invalid character");
    testError("class X { boolean[] a }; X.fromJson('{\"a\":[0,1,2]}').a", "invalid json");
    test("class X { String a }; class Y { X[] x }; def y = Y.fromJson('{\"x\":[{\"a\":\"1\"},{\"a\":\"2\"}]}'); y.x[0] instanceof X", true);
    test("class X { String a }; class Y { X[] x }; def y = Y.fromJson('{\"x\":[{\"a\":\"1\"},{\"a\":\"2\"}]}'); y.toString()", "[x:[[a:'1'], [a:'2']]]");
    test("class X { String a }; class Y { X[] x }; def y = Y.fromJson(' { \"x\" : [ { \"a\" : \"1\" } , { \"a\":\"2\" } ] } '); y.toString()", "[x:[[a:'1'], [a:'2']]]");
  }

  @Test public void instanceArrayToJson() {
    //fail("not implemented");
  }

  @Test public void instanceArrayFromJson() {
    //fail("not implemented");
  }

  @Test public void uuid() {
    test("uuid().size()", 36);
    test("uuid() != uuid()", true);
  }

  @Test public void _checkpoint() throws ExecutionException, InterruptedException {
    if (isAsync) {
      Map<UUID, byte[]> checkpoints = new HashMap<>();
      jactlEnv = new DefaultEnv() {
        @Override
        public void saveCheckpoint(UUID id, int checkpointId, byte[] checkpoint, String source, int offset, Object result, Consumer<Object> resumer) {
          checkpoints.put(id, checkpoint);
          resumer.accept(result);
        }
      };
      JactlContext context = getJactlContext(false);
      JactlScript  script  = Jactl.compileScript("_checkpoint(123)", Utils.mapOf(), context);
      assertEquals(123, script.eval(Utils.mapOf()));
      assertEquals(1, checkpoints.size());
      CompletableFuture result = new CompletableFuture();
      context.recoverCheckpoint(checkpoints.values().iterator().next(), value -> result.complete(value));
      assertEquals(123, result.get());
    }
  }

  @Test public void _checkpointWithIO() throws ExecutionException, InterruptedException {
    if (isAsync) {
      Map<UUID, byte[]> checkpoints = new HashMap<>();
      jactlEnv = new DefaultEnv() {
        @Override
        public void saveCheckpoint(UUID id, int checkpointId, byte[] checkpoint, String source, int offset, Object result, Consumer<Object> resumer) {
          checkpoints.put(id, checkpoint);
          resumer.accept(result);
        }
      };
      JactlContext context = getJactlContext(false);

      JactlScript scriptOut = Jactl.compileScript("print 'foo'; _checkpoint(null); print 'bar'", Utils.mapOf(), context);
      StringWriter writerBefore = new StringWriter();
      StringWriter writerAfter = new StringWriter();
      scriptOut.eval(Utils.mapOf(), null, writerBefore, null);
      context.recoverCheckpoint(checkpoints.values().iterator().next(), value -> { }, null, writerAfter);
      checkpoints.clear();

      JactlScript scriptIn = Jactl.compileScript("nextLine(); _checkpoint(null); nextLine()", Utils.mapOf(), context);
      StringReader readerBefore = new StringReader("Hello\nWorld!");
      StringReader readerAfter = new StringReader("Jactl!");
      String first = (String) scriptIn.eval(Utils.mapOf(), readerBefore, null, null);
      CompletableFuture result = new CompletableFuture();
      context.recoverCheckpoint(checkpoints.values().iterator().next(), result::complete, readerAfter, null);
      String second = (String) result.get();
      checkpoints.clear();

      assertEquals("foobar", writerBefore.toString());
      assertEquals("bar", writerAfter.toString());

      assertEquals("World!", first);
      assertEquals("Jactl!", second);
    }
  }

  private void checkpointTest(String source, Object commitExpected, Object recoverExpected) throws InterruptedException, ExecutionException {
    checkpointTest(source, commitExpected, recoverExpected, null);
  }
  
  private void checkpointTest(String source, Object commitExpected, Object recoverExpected, Object scriptContext) {
    try {
      _checkpointTest(source, commitExpected, recoverExpected, false, scriptContext);
      _checkpointTest(source, commitExpected, recoverExpected, true, scriptContext);
    }
    catch (ExecutionException|InterruptedException e) {
      e.printStackTrace();
      fail(e.getMessage());
    }
  }

  private void _checkpointTest(String source, Object commitExpected, Object recoverExpected, boolean loopDetection, Object scriptContext) throws InterruptedException, ExecutionException {
    Map<UUID,List<Pair<Integer,byte[]>>> checkpoints = new HashMap<>();
    jactlEnv = new DefaultEnv() {
      @Override public void saveCheckpoint(UUID id, int checkpointId, byte[] checkpoint, String source, int offset, Object result, Consumer<Object> resumer) {
        checkpoints.putIfAbsent(id, new ArrayList<>());
        List<Pair<Integer, byte[]>> list   = checkpoints.get(id);
        int                         nextId = list.size() == 0 ? 1 : list.get(list.size() - 1).first + 1;
        if (nextId != checkpointId) {
          resumer.accept(new RuntimeError("Checkpoint id (" + checkpointId + ") does not match expected value of " + nextId, source, offset));
        }
        else {
          list.add(Pair.of(checkpointId, checkpoint));
          resumer.accept(result);
        }
      }
    };
    JactlContext sourceContext = getJactlContext(loopDetection);
    JactlContext destinationContext = getJactlContext(loopDetection);
    JactlScript script = Jactl.compileScript(source, Utils.mapOf(), sourceContext);
    Jactl.compileScript(source, Utils.mapOf(), destinationContext);   // make sure script exists in destination
    assertEquals(commitExpected, script.eval(Utils.mapOf(), scriptContext));
    if (!isAsync) {
      return;
    }
    assertEquals(1, checkpoints.size());
    UUID                        key  = checkpoints.keySet().iterator().next();
    List<Pair<Integer, byte[]>> list = checkpoints.get(key);
    for (int i = 0; i < list.size(); i++) {
      Pair<Integer, byte[]> pair = list.get(i);
      checkpoints.clear();
      checkpoints.put(key, new ArrayList() {{ add(pair); }});
      CompletableFuture future = new CompletableFuture();
      destinationContext.recoverCheckpoint(pair.second, value -> future.complete(value));
      Object result = future.get();
      if (result instanceof Throwable) {
        ((Throwable) result).printStackTrace();
        fail(((Throwable) result).getMessage());
      }
      if (i == list.size() - 1) {
        assertEquals(recoverExpected, result);
      }
      else {
        assertEquals(commitExpected, result);
      }
    }
    if (list.size() > 1) {
      checkpoints.put(key, list);
      CompletableFuture result = new CompletableFuture();
      destinationContext.recoverCheckpoint(list.get(0).second, value -> result.complete(value));
      Object err = result.get();
      assertTrue(err instanceof RuntimeError && ((RuntimeError) err).getMessage().contains("does not match expected"));
    }
  }

  @Test public void checkpoint() throws ExecutionException, InterruptedException {
    checkpointTest("checkpoint{ 1 }{ 2 }", 1, 2);
    checkpointTest("checkpoint{ [1,2,3] }{ 'abc' }", Utils.listOf(1,2,3), "abc");
    checkpointTest("checkpoint{1}{2}; checkpoint{3}{4}", 3, 4);
    checkpointTest("checkpoint{1}{2}; checkpoint{5}{6}; checkpoint{3}{4}", 3, 4);
    checkpointTest("checkpoint{1}{2}; checkpoint{sleep(0,5)}{sleep(0,6)}; checkpoint{sleep(0,3)}{sleep(0,4)}", 3, 4);
    checkpointTest("10.each{ x -> checkpoint{x}{x+1} }; checkpoint{3}{4}", 3, 4);
    checkpointTest("10.each{ x -> checkpoint{sleep(0,x)}{sleep(0,x+1)} }; checkpoint{sleep(0,3)}{sleep(0,4)}", 3, 4);
    checkpointTest("checkpoint{ [1,2,3].map{ sleep(0,it) } }{ 'abc'.map{ sleep(0,it) }.join() }", Utils.listOf(1,2,3), "abc");
    checkpointTest("def x = checkpoint{ [1,2,3] }{ 'abc' }; checkpoint{ [1,2,3] }{ 'abc' }", Utils.listOf(1,2,3), "abc");
    checkpointTest("def x = checkpoint{ [1,2,3] }{ 'abc' }; checkpoint{ sleep(0,[1,2,3]) }{ sleep(0,'abc') }", Utils.listOf(1,2,3), "abc");
    checkpointTest("def x = checkpoint{ [1,2,3].map{ sleep(0,it) } }{ 'abc'.map{ sleep(0,it) }.join() }; checkpoint{ sleep(0,[1,2,3]) }{ sleep(0,'abc') }", Utils.listOf(1,2,3), "abc");
    checkpointTest("[[1,2,3],[4,5,6]].transpose().map{ _checkpoint(it) }.size()", 3L, 3L);
  }
  
  @Test public void checkpointWithInvocationContext() throws ExecutionException, InterruptedException {
    try {
      Jactl.function()
           .name("testFunction")
           .impl(BuiltinFunctionTests2.class, "testFunctionCheckpoint")
           .register();
      Jactl.function()
           .name("testFunction2")
           .impl(BuiltinFunctionTests2.class, "testFunctionCheckpoint2")
           .register();
      
      Object invocationContext = new Object();
      checkpointTest("checkpoint{ testFunction() }{ testFunction() }", invocationContext, null, invocationContext);

      JactlContext jactlContext = JactlContext.create().build();
      jactlContext.getRegisteredClasses().registerCheckpointer(InvocationContext.class, (checkpointer, obj) -> checkpointer.writeCInt(((InvocationContext)obj).value));
      jactlContext.getRegisteredClasses().registerRestorer(InvocationContext.class, restorer -> new InvocationContext(restorer.readCInt()));
      
      Object invocationContext2 = new InvocationContext(123);
      checkpointTest("checkpoint{ testFunction2() }{ testFunction2() }", 123, 123, invocationContext2);
    }
    finally {
      Functions.INSTANCE.deregisterFunction("testFunction");
      Functions.INSTANCE.deregisterFunction("testFunction2");
    }
  }
  
  public static Object testFunctionCheckpoint() {
    return RuntimeState.getState().getInvocationContext();
  }

  private static class InvocationContext {
    int value;
    InvocationContext(int value) { this.value = value; }
  }
  
  public static Object testFunctionCheckpoint2() {
    return ((InvocationContext)RuntimeState.getState().getInvocationContext()).value;
  }

  @Test public void checkpointMapListKeys() throws ExecutionException, InterruptedException {
    checkpointTest("def m = [:]; m[[1]] = 123; checkpoint({},{}); m[[1]]", 123, 123, null);
    checkpointTest("def m = [:]; def k = [1]; m[k] = 123; checkpoint({},{}); m[k]", 123, 123, null);
  }
  
  @Test public void checkpointMapCollectionKeys() throws ExecutionException, InterruptedException {
    test("def k = [1]; def m = [(k):123]; m[k]", 123);
    test("def k = [1,2]; def m = [(k):123]; m", Utils.mapOf(Utils.listOf(1,2), 123));
    test("def m = [:]; def k = [1,2]; m[k] = 'v'; [m[k], m[[1,2]]]", Utils.listOf("v", "v"));
    test("def m = [:]; def k = [1,2]; def l = [k]; m[k] = 'v'; m[[1,2]]", "v");
    test("def m = [:]; m[[a:[1,2]]] = 'v'; m[[a:[1,2]]]", "v");
    test("class X { int i; List l }; def m = [:]; m[new X(1,[2,3])] = 'v'; m[new X(1,[2,3])]", "v");
    test("def m = [:]; m[[1,[2,[3,[4]]]]] = 'deep'; m[[1,[2,[3,[4]]]]]", "deep");
    test("def k1 = [1]; def k2 = [2]; def m = [(k1):'a', (k2):'b']; def all = [k2, k1, m]; [m[[1]], m[[2]], m.size()]", Utils.listOf("a", "b", 2));
    test("def g = [[1,'a'],[1,'b'],[2,'c']].groupBy{ [it[0]] }; g[[1]]", Utils.listOf(Utils.listOf(1,"a"), Utils.listOf(1,"b")));
    test("class N { def next; int v }; def a = new N(null, 1); def b = new N(a, 2); a.next = b; def m = [(a.v):a]; m[1].next.next.v", 1);
    test("class X { int i; def f = { i * 10 } }; def x = new X(3); def m = [(x):'v']; [m[x], m.map{ it[0].f() }]", Utils.listOf("v", Utils.listOf(30)));
  }

  public static Object uncheckpointableObj() { return new Object(); }

  @Test public void checkpointLargeMultiByteStrings() throws ExecutionException, InterruptedException {
    checkpointTest("def s = '😀💯💩' * 3000; checkpoint({},{}); s.size()", 18000, 18000);
    checkpointTest("def s = '中' * 6000; checkpoint({},{}); s.size()", 6000, 6000);
    checkpointTest("Decimal d = 1.5; def s = '中' * 6000; checkpoint({},{}); (s + d).size()", 6003, 6003);
  }

  @Test public void checkpointNegativeLongsAtBufferBoundary() throws ExecutionException, InterruptedException {
    checkpointTest("def l = [1.0]; for (int i = 0; i < 1600; i++) { l <<= -1L }; Decimal d = 1.0; " +
                   "for (int p = 0; p < 11; p++) { l[0] = d; checkpoint({},{}); d = d * 10 }; l.size()", 1601, 1601);
  }

  @Test public void checkpointAfterFailedCheckpoint() throws Exception {
    try {
      Jactl.function().name("uncheckpointableObj").impl(BuiltinFunctionTests2.class, "uncheckpointableObj").register();
      List<byte[]> saved = new ArrayList<>();
      JactlEnv env = new DefaultEnv() {
        @Override public void saveCheckpoint(UUID id, int checkpointId, byte[] checkpoint, String source, int offset, Object result, Consumer<Object> resumer) {
          saved.add(checkpoint);
          resumer.accept(result);
        }
      };
      CompletableFuture<Object> failed = new CompletableFuture<>();
      Jactl.compileScript("def a = 'AAA'; def b = 'BBB'; def o = uncheckpointableObj(); checkpoint(commit:{0}, recover:{1}); a + b",
                          new HashMap<>(), JactlContext.create().environment(env).build())
           .run(new HashMap<>(), failed::complete);
      Object err = failed.get();
      assertTrue(err instanceof RuntimeError && ((RuntimeError)err).getMessage().contains("could not locate a registered checkpoint function"));
      assertEquals(0, saved.size());

      String main = "def x = 'BBB'; def y = 'AAA'; def z = 'CCC'; checkpoint(commit:{0}, recover:{1}); x + y + z";
      CompletableFuture<Object> ok = new CompletableFuture<>();
      Jactl.compileScript(main, new HashMap<>(), JactlContext.create().environment(env).build()).run(new HashMap<>(), ok::complete);
      assertEquals("BBBAAACCC", ok.get());
      assertEquals(1, saved.size());

      // Restore in a new context                                                                                                                                                                                 
      JactlContext context2 = JactlContext.create().environment(env).build();
      Jactl.compileScript(main, new HashMap<>(), context2);
      CompletableFuture<Object> restored = new CompletableFuture<>();
      context2.recoverCheckpoint(saved.get(0), restored::complete);
      assertEquals("BBBAAACCC", restored.get());
    }
    finally {
      Jactl.deregister("uncheckpointableObj");
    }
  }

  @Test public void restoreCorruptedCheckpoint() throws Exception {
    List<byte[]> saved = new ArrayList<>();
    JactlEnv env = new DefaultEnv() {
      @Override
      public void saveCheckpoint(UUID id, int checkpointId, byte[] checkpoint, String source, int offset, Object result, Consumer<Object> resumer) {
        saved.add(checkpoint);
        resumer.accept(result);
      }
    };
    CompletableFuture<Object> result       = new CompletableFuture<>();
    JactlContext              jactlContext = JactlContext.create().environment(env).invokeDynamic(invokeDynamic).build();
    Jactl.compileScript("int[] i = new int[10]; List l = 100.map(); Map m = 100.collectEntries{ [it.map(), it] }; checkpoint(commit:{0}, recover:{1}); 3", new HashMap<>(), jactlContext)
         .run(new HashMap<>(), result::complete);
    assertEquals(3, result.get());
    assertEquals(1, saved.size());

    byte[] checkpoint = saved.get(0);
    CompletableFuture<Object> result2 = new CompletableFuture<>();
    jactlContext.recoverCheckpoint(saved.get(0), result2::complete);
    assertEquals(3, result2.get());
    
    for (int i = 0; i < checkpoint.length - 1; i++) {
      CompletableFuture<Object> result3 = new CompletableFuture<>();
      try {
        jactlContext.recoverCheckpoint(Arrays.copyOf(checkpoint, i), result3::complete);
        fail("Expected IllegalStateException");
      }
      catch (IllegalStateException e) {
        assertTrue(e.getMessage().contains("Corrupt checkpoint"));
      }
      catch (Throwable e) {
        e.printStackTrace();
        fail("Expected IllegalStateException but got " + e);
      }
    }

    Random rnd = new Random(0);
    for (int i = 0; i < 10000; i++) {
      byte[] copy = Arrays.copyOf(checkpoint, checkpoint.length);
      for (int j = 0; j < 5; j++) {
        copy[rnd.nextInt(copy.length)] = (byte)rnd.nextInt(256);
      }
      try {
        CompletableFuture<Object> result3 = new CompletableFuture<>();
        jactlContext.recoverCheckpoint(copy, result3::complete);
        Object obj = result3.get();
        if (obj instanceof Throwable) {
          //((Throwable) obj).printStackTrace();
        }
      }
      catch (IllegalStateException e) {
        if (!e.getMessage().toLowerCase().contains("corrupt checkpoint")) {
          e.printStackTrace();
          fail("IllegalStateException with bad messsage");
        }
      }
      catch (Throwable e) {
        e.printStackTrace();
        fail("Expected IllegalStateException but got " + e);
      }
    }
  }
  
  @Test public void evalCheckpointing() {
    skipCheckpointTests = true;
    BiConsumer<String,String> checkpointError = (code, err) -> {
      try {
        checkpointTest(code, null, null, null);
        fail("Expecting error '" + err + "'");
      }
      catch (RuntimeError e) {
        if (!e.getMessage().toLowerCase().contains(err.toLowerCase())) {
          fail("Error did not contain expected text: error=" + e.getMessage());
        }
      }
    };
    if (isAsync) {
      testError("def m = [:]; eval('checkpoint({},{})', m)", "Checkpointing not currently supported from within eval()");
      testError("def m = [:]; eval('''eval('checkpoint({},{})')''',m)", "Checkpointing not currently supported from within eval()");
      test("def x = eval('{ x -> x*x }'); x(2)", 4);
      checkpointError.accept("def x = eval('{ x -> x*x }'); checkpoint{ x(2) }{ x(2) }", "Checkpointing not currently supported");
      test("def m = [f:null]; eval('f = { x -> x*x }', m); m.f(2)", 4);
      checkpointError.accept("def m = [f:null]; eval('f = { x -> x*x }', m); checkpoint{ m.f(2) }{ m.f(2) }", "Checkpointing not currently supported");
      test("def m = [f:null]; eval('class X { def f(x){ x*x } }; f = new X().f', m); m.f(2)", 4);
      checkpointError.accept("def m = [f:null]; eval('class X { def f(x){ x*x } }; f = new X().f', m); checkpoint{ m.f(2) }{ m.f(2) }", "Checkpointing not currently supported");
      checkpointError.accept("def x = eval('class X{}; new X()'); checkpoint{1}{2}", "Checkpointing not currently supported");
    }
  }

  @Test public void nullCheckpointClosures() throws ExecutionException, InterruptedException {
    if (isAsync) {
      checkpointTest("checkpoint(null, null); 1", 1, 1, null);
      checkpointTest("checkpoint({}, null); 1", 1, 1, null);
      checkpointTest("checkpoint(null, {}); 1", 1, 1, null);
      checkpointTest("checkpoint(); 1", 1, 1, null);
      checkpointTest("checkpoint(null); 1", 1, 1, null);
      checkpointTest("checkpoint({}); 1", 1, 1, null);
    }
  }
  
  @Test public void functionWithDefaults() {
    try {
      Jactl.function().name("testFunc").param("arg", 10).impl(BuiltinFunctionTests2.class, "testFunc").register();
      test("testFunc(3)", 9);
      test("testFunc()", 100);
    }
    finally {
      Jactl.deregister("testFunc");
    }
  }

  @Test public void contextWithSeparateFunctions() {
    try {
      JactlContext contextBefore = JactlContext.create()
                                               .hasOwnFunctions(true)
                                               .build();
      try {
        JactlScript compiled = Compiler.compileScript("testFunc(3)", contextBefore, packageName, globals);
      }
      catch (CompileError e) {
        assertTrue(e.getMessage().contains("unknown variable 'testFunc'"));
      }
      JactlScript compiled = Compiler.compileScript("sleep(1,99)", contextBefore, packageName, globals);
      assertEquals(99,compiled.eval(globals));

      Jactl.function().name("testFunc").param("arg", 10).impl(BuiltinFunctionTests2.class, "testFunc").register();
      test("testFunc(3)", 9);
      test("testFunc()", 100);

      JactlContext contextAfter = JactlContext.create()
                                              .hasOwnFunctions(true)
                                              .build();
      compiled = Compiler.compileScript("testFunc(3)", contextAfter, packageName, globals);
      assertEquals(9, compiled.eval(globals));
      compiled = Compiler.compileScript("sleep(1,99)", contextBefore, packageName, globals);
      assertEquals(99,compiled.eval(globals));

      contextBefore.function().name("testFunc2").param("arg", 9).impl(BuiltinFunctionTests2.class, "testFunc").register();

      contextAfter.function().name("testFunc2").param("arg", 10).impl(BuiltinFunctionTests2.class, "testFunc").register();
      compiled = Compiler.compileScript("testFunc2()", contextAfter, packageName, globals);
      assertEquals(100, compiled.eval(globals));

      contextBefore.function().name("testFunc2").param("arg", 10).impl(BuiltinFunctionTests2.class, "testFunc").register();
      compiled = Compiler.compileScript("testFunc2()", contextBefore, packageName, globals);
      assertEquals(100, compiled.eval(globals));
      contextBefore.deregister("testFunc2");
      try {
        Compiler.compileScript("testFunc2()", contextBefore, packageName, globals);
        fail("Expected CompileError");
      }
      catch (CompileError e) {
        assertTrue(e.getMessage().contains("unknown variable 'testFunc2'"));
      }
    }
    finally {
      Jactl.deregister("testFunc");
    }
  }

  @Test public void contextWithSeparateMethods() {
    try {
      JactlContext contextBefore = JactlContext.create()
                                               .hasOwnFunctions(true)
                                               .build();
      try {
        JactlScript compiled = Compiler.compileScript("3.testMethod()", contextBefore, packageName, globals);
      }
      catch (CompileError e) {
        assertTrue(e.getMessage().contains("No such method 'testMethod'"));
      }

      Jactl.method(INT).name("testMethod").param("arg", 10).impl(BuiltinFunctionTests2.class, "testMethod").register();
      test("3.testMethod(3)", 9);
      test("3.testMethod()", 30);

      JactlContext contextAfter = JactlContext.create()
                                              .hasOwnFunctions(true)
                                              .build();
      JactlScript compiled = Compiler.compileScript("3.testMethod(3)", contextAfter, packageName, globals);
      assertEquals(9, compiled.eval(globals));
      compiled = Compiler.compileScript("3.testMethod()", contextAfter, packageName, globals);
      assertEquals(30,compiled.eval(globals));

      contextBefore.method(INT).name("testMethod2").param("arg", 10).impl(BuiltinFunctionTests2.class, "testMethod").register();
      compiled = Compiler.compileScript("4.testMethod2()", contextBefore, packageName, globals);
      assertEquals(40, compiled.eval(globals));
      contextBefore.deregister(INT, "testMethod2");
      try {
        Compiler.compileScript("4.testMethod2()", contextBefore, packageName, globals);
        fail("Expected CompileError");
      }
      catch (CompileError e) {
        assertTrue(e.getMessage().contains("No such method 'testMethod2'"));
      }
    }
    finally {
      Jactl.deregister("testFunc");
    }
  }

  @Test public void methodWithDefaults() {
    try {
      Jactl.method(INT).name("testMethod").param("arg", 10).impl(BuiltinFunctionTests2.class, "testMethod").register();
      test("3.testMethod(3)", 9);
      test("3.testMethod()", 30);
    }
    finally {
      Jactl.deregister("testFunc");
    }
  }

  @Test public void varArgs() {
    try {
      Jactl.function().name("varArgsFunc").param("str").param("i").param("args", new Object[0]).impl(BuiltinFunctionTests2.class, "varArgsFunc").register();
      Jactl.function().name("varArgsFuncAsync").param("str").param("i").param("args", new Object[0]).impl(BuiltinFunctionTests2.class, "varArgsFuncAsync").register();
      Jactl.method(ANY).name("varArgsMethod").param("str").param("i").param("args", new Object[0]).impl(BuiltinFunctionTests2.class, "varArgsMethod").register();
      Jactl.method(ANY).name("varArgsMethodAsync").param("str").param("i").param("args", new Object[0]).impl(BuiltinFunctionTests2.class, "varArgsMethodAsync").register();

      test("varArgsFunc('abc', 1L)", "abc1");
      test("varArgsFunc('abc', 1.1234)", "abc1");
      test("varArgsFunc('abc', 1, 2, 'b', [1,2,3])", "abc12:b:[1, 2, 3]");
      test("def x = 'abc'; def y = 1L; varArgsFunc(x, y)", "abc1");
      test("def x = 'abc'; def y = 1.234; varArgsFunc(x, y)", "abc1");
      test("varArgsFunc(str:'abc', i:1L)", "abc1");
      test("varArgsFunc(str:'abc', i:1.1234)", "abc1");
      test("varArgsFunc(str:'abc', i:1, args:[2, 'b', [1,2,3]])", "abc12:b:[1, 2, 3]");
      test("def f = varArgsFunc; f('abc', 1L)", "abc1");
      test("def f = varArgsFunc; f('abc', 1.1234)", "abc1");
      test("def f = varArgsFunc; f('abc', 1, 2, 'b', [1,2,3])", "abc12:b:[1, 2, 3]");
      test("def x = 'abc'; def y = 1L; def f = varArgsFunc; f(x, y)", "abc1");
      test("def x = 'abc'; def y = 1.234; def f = varArgsFunc; f(x, y)", "abc1");
      test("def f = varArgsFunc; f(str:'abc', i:1L)", "abc1");
      test("def f = varArgsFunc; f(str:'abc', i:1.1234)", "abc1");
      test("def f = varArgsFunc; f(str:'abc', i:1, args:[2, 'b', [1,2,3]])", "abc12:b:[1, 2, 3]");

      test("varArgsFuncAsync('abc', 1L)", "abc1");
      test("varArgsFuncAsync('abc', 1.1234)", "abc1");
      test("varArgsFuncAsync('abc', 1, 2, 'b', [1,2,3])", "abc12:b:[1, 2, 3]");
      test("def x = 'abc'; def y = 1L; varArgsFuncAsync(x, y)", "abc1");
      test("def x = 'abc'; def y = 1.234; varArgsFuncAsync(x, y)", "abc1");
      test("varArgsFuncAsync(str:'abc', i:1L)", "abc1");
      test("varArgsFuncAsync(str:'abc', i:1.1234)", "abc1");
      test("varArgsFuncAsync(str:'abc', i:1, args:[2, 'b', [1,2,3]])", "abc12:b:[1, 2, 3]");
      test("def f = varArgsFuncAsync; f('abc', 1L)", "abc1");
      test("def f = varArgsFuncAsync; f('abc', 1.1234)", "abc1");
      test("def f = varArgsFuncAsync; f('abc', 1, 2, 'b', [1,2,3])", "abc12:b:[1, 2, 3]");
      test("def x = 'abc'; def y = 1L; def f = varArgsFuncAsync; f(x, y)", "abc1");
      test("def x = 'abc'; def y = 1.234; def f = varArgsFuncAsync; f(x, y)", "abc1");
      test("def f = varArgsFuncAsync; f(str:'abc', i:1L)", "abc1");
      test("def f = varArgsFuncAsync; f(str:'abc', i:1.1234)", "abc1");
      test("def f = varArgsFuncAsync; f(str:'abc', i:1, args:[2, 'b', [1,2,3]])", "abc12:b:[1, 2, 3]");

      test("def obj = 'obj'; obj.varArgsMethod('abc', 1L)", "objabc1");
      test("def obj = 'obj'; obj.varArgsMethod('abc', 1.1234)", "objabc1");
      test("def obj = 'obj'; obj.varArgsMethod('abc', 1, 2, 'b', [1,2,3])", "objabc12:b:[1, 2, 3]");
      test("def obj = 'obj'; def x = 'abc'; def y = 1L; obj.varArgsMethod(x, y)", "objabc1");
      test("def obj = 'obj'; def x = 'abc'; def y = 1.234; obj.varArgsMethod(x, y)", "objabc1");
      test("def obj = 'obj'; obj.varArgsMethod(str:'abc', i:1L)", "objabc1");
      test("def obj = 'obj'; obj.varArgsMethod(str:'abc', i:1.1234)", "objabc1");
      test("def obj = 'obj'; obj.varArgsMethod(str:'abc', i:1, args:[2, 'b', [1,2,3]])", "objabc12:b:[1, 2, 3]");
      test("def obj = 'obj'; def f = obj.varArgsMethod; f('abc', 1L)", "objabc1");
      test("def obj = 'obj'; def f = obj.varArgsMethod; f('abc', 1.1234)", "objabc1");
      test("def obj = 'obj'; def f = obj.varArgsMethod; f('abc', 1, 2, 'b', [1,2,3])", "objabc12:b:[1, 2, 3]");
      test("def obj = 'obj'; def x = 'abc'; def y = 1L; def f = obj.varArgsMethod; f(x, y)", "objabc1");
      test("def obj = 'obj'; def x = 'abc'; def y = 1.234; def f = obj.varArgsMethod; f(x, y)", "objabc1");
      test("def obj = 'obj'; def f = obj.varArgsMethod; f(str:'abc', i:1L)", "objabc1");
      test("def obj = 'obj'; def f = obj.varArgsMethod; f(str:'abc', i:1.1234)", "objabc1");
      test("def obj = 'obj'; def f = obj.varArgsMethod; f(str:'abc', i:1, args:[2, 'b', [1,2,3]])", "objabc12:b:[1, 2, 3]");

      test("def obj = 'obj'; obj.varArgsMethodAsync('abc', 1L)", "objabc1");
      test("def obj = 'obj'; obj.varArgsMethodAsync('abc', 1.1234)", "objabc1");
      test("def obj = 'obj'; obj.varArgsMethodAsync('abc', 1, 2, 'b', [1,2,3])", "objabc12:b:[1, 2, 3]");
      test("def obj = 'obj'; def x = 'abc'; def y = 1L; obj.varArgsMethodAsync(x, y)", "objabc1");
      test("def obj = 'obj'; def x = 'abc'; def y = 1.234; obj.varArgsMethodAsync(x, y)", "objabc1");
      test("def obj = 'obj'; obj.varArgsMethodAsync(str:'abc', i:1L)", "objabc1");
      test("def obj = 'obj'; obj.varArgsMethodAsync(str:'abc', i:1.1234)", "objabc1");
      test("def obj = 'obj'; obj.varArgsMethodAsync(str:'abc', i:1, args:[2, 'b', [1,2,3]])", "objabc12:b:[1, 2, 3]");
      test("def obj = 'obj'; def f = obj.varArgsMethodAsync; f('abc', 1L)", "objabc1");
      test("def obj = 'obj'; def f = obj.varArgsMethodAsync; f('abc', 1.1234)", "objabc1");
      test("def obj = 'obj'; def f = obj.varArgsMethodAsync; f('abc', 1, 2, 'b', [1,2,3])", "objabc12:b:[1, 2, 3]");
      test("def obj = 'obj'; def x = 'abc'; def y = 1L; def f = obj.varArgsMethodAsync; f(x, y)", "objabc1");
      test("def obj = 'obj'; def x = 'abc'; def y = 1.234; def f = obj.varArgsMethodAsync; f(x, y)", "objabc1");
      test("def obj = 'obj'; def f = obj.varArgsMethodAsync; f(str:'abc', i:1L)", "objabc1");
      test("def obj = 'obj'; def f = obj.varArgsMethodAsync; f(str:'abc', i:1.1234)", "objabc1");
      test("def obj = 'obj'; def f = obj.varArgsMethodAsync; f(str:'abc', i:1, args:[2, 'b', [1,2,3]])", "objabc12:b:[1, 2, 3]");
    }
    finally {
      Jactl.deregister("varArgsFunc");
      Jactl.deregister("varArgsFuncAsync");
      Jactl.deregister("varArgsMethod");
      Jactl.deregister("varArgsMethodAsync");
    }
  }

  public static int testFunc(Continuation c, int val) {
    return val * val;
  }

  public static int testMethod(int obj, Continuation c, int val) {
    return obj * val;
  }

  public static String varArgsFunc(String s, int i, Object... vargs) {
    return s + i + Arrays.stream(vargs).map(Object::toString).collect(Collectors.joining(":"));
  }

  public static String varArgsFuncAsync(Continuation c, String source, int offset, String s, int i, Object... vargs) {
    return s + i + Arrays.stream(vargs).map(Object::toString).collect(Collectors.joining(":"));
  }

  public static String varArgsMethod(Object obj, String s, int i, Object... vargs) {
    return obj.toString() + s + i + Arrays.stream(vargs).map(Object::toString).collect(Collectors.joining(":"));
  }

  public static String varArgsMethodAsync(Object obj, Continuation c, String source, int offset, String s, int i, Object... vargs) {
    return obj.toString() + s + i + Arrays.stream(vargs).map(Object::toString).collect(Collectors.joining(":"));
  }

}
