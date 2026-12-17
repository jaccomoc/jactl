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
import io.jactl.engine.JactlScriptEngine;
import io.jactl.resolver.Resolver;
import io.jactl.runtime.BuiltinFunctions;
import io.jactl.runtime.Functions;
import io.jactl.runtime.RuntimeError;
import io.jactl.runtime.RuntimeState;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.StringReader;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

public class BaseTest {
  protected int                debugLevel;
  protected boolean            checkClasses = true;
  protected String             packageName;
  protected Map<String,Object> globals;
  protected boolean            isAsync;
  protected boolean            useAsyncDecorator;
  protected boolean            classAccessToGlobals;
  protected boolean            alwaysEvalConsts;
  protected boolean            replModeEnabled;
  protected boolean            allowUndeclaredGlobals = false;
  protected boolean            allowHostAccess      = false;
  protected Predicate<String>  allowHostClassLookup = null;
  protected boolean            skipCheckpointTests;
  protected boolean            runTestsWithAllowHostAccess = false;
  protected boolean            invokeDynamic = true;
  protected JactlEnv           jactlEnv;
  protected long               maxIterations = 1_000_000_000L;
  protected int                maxExecutionTimeMs = 1_000_000;
  protected int                maxDigits = 10000;
  protected int                minScale = 10;
  protected boolean            limitsSet = false;
  protected boolean            globalAliases = true;
  
  protected static int testCounter = 0;
  protected static int testVariationCounter = 0;

  @BeforeEach
  public void setUp() {
    isAsync              = Boolean.valueOf(System.getProperty(JactlScriptEngine.JACTL_ASYNC, "true"));
    debugLevel           = 0;
    packageName          = Utils.DEFAULT_JACTL_PKG;
    globals              = new HashMap<>();
    useAsyncDecorator    = true;
    classAccessToGlobals = false;
    alwaysEvalConsts     = false;
    replModeEnabled      = true;
    skipCheckpointTests  = false;
    jactlEnv             = new DefaultEnv();
    invokeDynamic        = true;
    globalAliases        = true;

    Jactl.function()
         .name("_checkpoint")
         .param("data", null)
         .impl(BuiltinFunctions.class, "_checkpoint")
         .register();
  }

  @AfterEach
  public void cleanUp() {
    Functions.INSTANCE.deregisterFunction("_checkpoint");
  }

  protected void doTest(String code, Object expected) {
    doTest(code, true, false, false, expected);
  }

  protected void doTest(String code, Object expected, boolean testAsync) {
    doTest(code, true, false, testAsync, expected);
  }

  protected void doTest(String code, boolean evalConsts, boolean replMode, boolean testAsync, Object expected) {
    doTest(Utils.listOf(), code, evalConsts, replMode, testAsync, expected);
  }

  protected void doTest(List<String> classCode, String scriptCode, boolean evalConsts, boolean replMode, boolean testAsync, Object expected) {
    doTest(classCode, scriptCode, null, null, evalConsts, replMode, testAsync, expected);
  }

  protected void doTest(List<String> classCode, String scriptCode, Object expected) {
    doTest(classCode, scriptCode, true, false, false, expected);
  }
  
  protected void test(String scriptCode, String input, ByteArrayOutputStream output, Object expected) {
    doTest(Utils.listOf(), scriptCode, input, output, true, false, false, expected);
  }
  
  protected void doTest(List<String> classCode, String scriptCode, String input, ByteArrayOutputStream output, boolean evalConsts, boolean replMode, boolean testAsync, Object expected) {
    if (!limitsSet) {
      checkEqual(expected, doRun(classCode, scriptCode, input, output, evalConsts, replMode, testAsync, false));
      if (output != null) {
        output.reset();
      }
    }
    checkEqual(expected, doRun(classCode, scriptCode, input, output, evalConsts, replMode, testAsync, true));
  }

  protected Object doRun(List<String> classCode, String scriptCode, String input, ByteArrayOutputStream output, boolean evalConsts, boolean replMode, boolean testAsync, boolean loopDetection) {
    testVariationCounter++;
    try {
      JactlContext jactlContext = getJactlContext(evalConsts, replMode, false, loopDetection);

      Map<String, Object> bindings = createGlobals();

      Function<Expr,Expr> asyncDecorator = testAsync ? expr -> sleepify(expr) : null;
      classCode.forEach(code -> compileClass(code, jactlContext, packageName, asyncDecorator, createGlobals()));

      JactlScript compiled = compileScript(scriptCode, jactlContext, packageName, asyncDecorator, bindings);

      // Run everything twice to make sure second time through the invokeDynamic does the right thing
      // since the first time we install a new call site but still invoke the wrapper. Second time we
      // actually use what was installed by the bootstrap.
      if (input == null && output == null) {
        Map newBindings = new HashMap(bindings);
        compiled.eval(newBindings);
        return compiled.eval(bindings);
      }
      else {
        Map newBindings = new HashMap(bindings);
        ByteArrayOutputStream devNull = new ByteArrayOutputStream();
        compiled.eval(newBindings, input == null ? null : new BufferedReader(new StringReader(input)), output == null ? null: new PrintStream(devNull));
        return compiled.eval(bindings, input == null ? null : new BufferedReader(new StringReader(input)), output == null ? null: new PrintStream(output));
      }

    }
    catch (CompileError e) {
      e.getErrors().forEach(Throwable::printStackTrace);
      fail(e);
    }
    catch (Exception e) {
      e.printStackTrace();
      fail(e);
    }
    return null;
  }

  protected void doTestCheckpoint(String scriptCode, Object expected) {
    doTestCheckpoint(Utils.listOf(), scriptCode, expected, true);
  }

  protected void doTestCheckpoint(String scriptCode, Object expected, boolean checkpointify) {
    doTestCheckpoint(Utils.listOf(), scriptCode, expected, checkpointify);
  }

  protected void doTestCheckpoint(List<String> classCode, String scriptCode, Object expected) {
    doTestCheckpoint(classCode, scriptCode, expected, false, true);
  }
  
  protected void doTestCheckpoint(List<String> classCode, String scriptCode, Object expected, boolean checkpointify) {
    if (isAsync) {
      doTestCheckpoint(classCode, scriptCode, expected, false, checkpointify);
      doTestCheckpoint(classCode, scriptCode, expected, true, checkpointify);
    }
  }

  protected void doTestCheckpoint(List<String> classCode, String scriptCode, Object expected, boolean loopDetection, boolean checkpointify) {
    testVariationCounter++;
    try {
      int[] errors = {0};
      byte[][] savedCheckpoint = { null };
      UUID[]   savedId   = { null };
      UUID[]   deletedId = { null };
      final int[] savedCheckpointId = {0};
      final int[] lastCheckpointId = {0};
      jactlEnv = new DefaultEnv() {
        @Override public void saveCheckpoint(UUID id, int checkpointId, byte[] checkpoint, String source, int offset, Object result, Consumer<Object> resumer) {
          if (lastCheckpointId[0] + 1 != checkpointId) {
            resumer.accept(new RuntimeError("Checkpoint id of " + checkpointId + " does not match expected value of " + (lastCheckpointId[0] + 1), source, offset));
            return;
          }
          lastCheckpointId[0] = checkpointId;
          if (savedCheckpoint[0] == null) {
            savedCheckpoint[0] = checkpoint;
            savedCheckpointId[0] = checkpointId;
            savedId[0] = id;
          }
          resumer.accept(result);
        }

        @Override public void deleteCheckpoint(UUID id, int checkpointId) {
          if (lastCheckpointId[0] != checkpointId) {
            System.out.println("Delete: Checkpoint id of " + checkpointId + " does not match expected value of " + lastCheckpointId[0]);
            errors[0]++;
            return;
          }
          if (deletedId[0] != null) {
            System.out.println("Delete: checkpoint deleted multiple times, checkpointId=" + checkpointId);
            errors[0]++;
            return;
          }
          lastCheckpointId[0] = checkpointId;
          deletedId[0] = id;
        }
      };

      JactlContext jactlContext1 = getJactlContext(true, false, false, loopDetection);
      JactlContext jactlContext2 = getJactlContext(true, false, false, loopDetection);

      Map<String, Object> bindings = createGlobals();

      Function<Expr,Expr> asyncDecorator = expr -> checkpointify ? checkpointify(expr) : expr;
      classCode.forEach(code -> compileClass(code, jactlContext1, packageName, asyncDecorator, bindings));
      classCode.forEach(code -> compileClass(code, jactlContext2, packageName, asyncDecorator, bindings));

      JactlScript compiled = compileScript(scriptCode, jactlContext1, packageName, asyncDecorator, bindings);
      JactlScript compiled2 = compileScript(scriptCode, jactlContext2, packageName, asyncDecorator, bindings);

      Object result   = compiled.eval(bindings);
      checkEqual(expected, result);

      assertEquals(0, errors[0]);

      // Now loop, restoring first checkpoint until we have reached last checkpoint
      while (savedCheckpoint[0] != null) {
        assertNotNull(savedId[0]);
        assertNotNull(deletedId[0]);
        assertEquals(savedId[0], deletedId[0]);
        savedId[0] = deletedId[0] = null;
        byte[] checkpoint = savedCheckpoint[0];
        lastCheckpointId[0] = savedCheckpointId[0];
        savedCheckpoint[0] = null;
        savedCheckpointId[0] = 0;
        CompletableFuture future = new CompletableFuture();
        jactlContext2.recoverCheckpoint(checkpoint, recoveredResult -> future.complete(recoveredResult));
        checkEqual(expected, future.get());
        assertEquals(0, errors[0]);
      }
    }
    catch (Exception e) {
      e.printStackTrace();
      fail(e);
    }
  }

  protected static void checkEqual(Object expected, Object result) {
    if (expected instanceof String && ((String) expected).startsWith("#")) {
      expected = new BigDecimal(((String) expected).substring(1));
    }
    if (expected == null) {
      assertEquals(expected, result);
    }
    else {
      switch (expected.getClass().getName()) {
        case "[Z":
          assertTrue(result instanceof boolean[]);
          assertArrayEquals((boolean[]) expected, (boolean[]) result);
          break;
        case "[B":
          assertTrue(result instanceof byte[]);
          assertArrayEquals((byte[]) expected, (byte[]) result);
          break;
        case "[I":
          assertTrue(result instanceof int[]);
          assertArrayEquals((int[]) expected, (int[]) result);
          break;
        case "[J":
          assertTrue(result instanceof long[]);
          assertArrayEquals((long[]) expected, (long[]) result);
          break;
        case "[D":
          assertTrue(result instanceof double[]);
          assertArrayEquals((double[]) expected, (double[]) result);
          break;
        case "[Ljava.lang.String;":
          assertTrue(result instanceof Object[]);
          assertArrayEquals((String[]) expected, (String[]) result);
        case "[Ljava.lang.Object;":
          assertTrue(result instanceof Object[]);
          assertArrayEquals((Object[]) expected, (Object[]) result);
          break;
        case "[Ljava.math.BigDecimal;":
          assertTrue(result instanceof BigDecimal[]);
          assertArrayEquals((BigDecimal[]) expected, (BigDecimal[]) result);
          break;
        default:
          if (result instanceof Throwable) {
            ((Throwable) result).printStackTrace();
            fail(((Throwable) result).getMessage());
          }
          checkEquality(expected, result);
          break;
      }
    }
  }

  protected JactlContext getJactlContext(boolean loopDetection) {
    return getJactlContext(true, false, false, loopDetection);
  }

  protected JactlContext getJactlContext(boolean evalConsts, boolean replMode, boolean testCheckpoint, boolean loopDetection) {
    return getJactlContext(evalConsts, replMode, testCheckpoint, loopDetection ? maxIterations : -1, loopDetection ? maxExecutionTimeMs : -1);
  }
  
  protected JactlContext getJactlContext(boolean evalConsts, boolean replMode, boolean testCheckpoint, long maxIterations, int timeoutMs) {
    RuntimeState.resetState();
    JactlContext jactlContext = JactlContext.create()
                                            .environment(isAsync ? jactlEnv : null)
                                            .async(isAsync)
                                            .classAccessToGlobals(classAccessToGlobals)
                                            .evaluateConstExprs(evalConsts)
                                            .replMode(replMode)
                                            .invokeDynamic(invokeDynamic)
                                            .debug(debugLevel)
                                            .checkpoint(isAsync && testCheckpoint)
                                            .restore(isAsync && testCheckpoint)
                                            .checkClasses(checkClasses)
                                            .allowUndeclaredGlobals(allowUndeclaredGlobals)
                                            .allowHostAccess(allowHostAccess)
                                            .allowHostClassLookup(allowHostClassLookup)
                                            .maxLoopIterations(maxIterations)
                                            .maxExecutionTime(timeoutMs)
                                            .localAliasesForGlobals(globalAliases)
                                            .maxDecimalDigits(maxDigits)
                                            .minScale(minScale)
                                            .build();
    return jactlContext;
  }

  private static void checkEquality(Object o1, Object o2) {
    if (o1 == null && o2 == null) {
      return;
    }
    assertTrue(o1 != null, "Expected " + o1 + " but was " + o2);
    assertTrue(o2 != null, "Expected " + o1 + " but was " + o2);
    if (o1 instanceof StringBuilder) { o1 = o1.toString(); }
    if (o2 instanceof StringBuilder) { o2 = o2.toString(); }
    if (!o1.getClass().isArray() || !o2.getClass().isArray()) {
      assertEquals(o1, o2);
      return;
    }
    assertEquals(o1.getClass().isArray(), o2.getClass().isArray());
    assertEquals(o1.getClass().getComponentType(), o2.getClass().getComponentType());
    assertEquals(Array.getLength(o1), Array.getLength(o2));
    for (int i = 0; i < Array.getLength(o1); i++) {
      checkEquality(Array.get(o1, i), Array.get(o2, i));
    }
  }

  public void compileClass(String source, JactlContext jactlContext, String packageName, Function<Expr,Expr> exprDecorator, Map<String, Object> bindings) {
    doCompile(false, source, jactlContext, packageName, exprDecorator, bindings);
  }

  public JactlScript compileScript(String source, JactlContext jactlContext, String packageName, Function<Expr,Expr> exprDecorator, Map<String, Object> bindings) {
    return doCompile(true, source, jactlContext, packageName, exprDecorator, bindings);
  }

  public JactlScript doCompile(boolean isScript, String source, JactlContext jactlContext, String packageName, Function<Expr,Expr> exprDecorator, Map<String, Object> bindings) {
    if (exprDecorator == null) {
      if (isScript) {
        return Compiler.compileScript(source, jactlContext, packageName, bindings);
      }
      Compiler.compileClass(source, jactlContext, packageName, bindings);
      return null;
    }

    String         className = Utils.JACTL_SCRIPT_PREFIX + Utils.md5Hash(source);
    Parser         parser    = new Parser(new Tokeniser(source, true), jactlContext, packageName);
    Stmt.ClassDecl code      = isScript ? parser.parseScript(className) : parser.parseClass();
    ExprDecorator decorator = !useAsyncDecorator ? new ExprDecorator(Function.identity())
                                                 : new ExprDecorator(
        expr -> {
          assert expr != null;
          if (expr instanceof Expr.Block ||
              expr instanceof Expr.VarDecl || expr instanceof Expr.Noop ||
              expr instanceof Expr.TypeExpr || expr instanceof Expr.FunDecl ||
              expr instanceof Expr.MapLiteral && ((Expr.MapLiteral)expr).isNamedArgs ||
              expr instanceof Expr.Binary && ((Expr.Binary)expr).createIfMissing ||
              expr instanceof Expr.RegexSubst ||
              expr instanceof Expr.InvokeNew ||
              expr instanceof Expr.SpecialVar ||
              expr instanceof Expr.ForLoopIterableInit || expr instanceof Expr.ForLoopIteratorInit ||
              expr instanceof Expr.ForLoopIterNext || expr instanceof Expr.ForLoopIterHasNext ||
              expr instanceof Expr.ClassPath) {
            return expr;
          }
          if (expr instanceof Expr.Identifier &&
              ((Expr.Identifier)expr).identifier.getStringValue().equals(Utils.SUPER_VAR)) {
            // Don't wrap super.xxx() calls because wrapping super in async means super.f() would turn into
            // super(0,super).f() which would invoke this.f() and not super.f().
            return expr;
          }
          Expr newExpr = exprDecorator.apply(expr);
          newExpr.isResultUsed = expr.isResultUsed;
          expr.isResultUsed = true;
          return newExpr;
        });
    decorator.decorate(code);
    Resolver resolver = new Resolver(jactlContext, bindings, code.location);
    resolver.resolveScript(code);
    Analyser analyser = new Analyser(jactlContext);
    analyser.analyseClass(code);
    if (isScript) {
      return Compiler.compileWithCompletion(source, jactlContext, code);
    }
    Compiler.compileClass(source, jactlContext, packageName, code);
    return null;
  }

  private static Expr.Call sleepify(Expr expr) {
    Expr.Call caller = new Expr.Call(expr.location,
                                     new Expr.Identifier(expr.location.newIdent("sleep")),
                                     Utils.listOf(new Expr.Literal(new Token(TokenType.LONG_CONST, expr.location).setValue(0)),
                                                  expr));
    caller.isInitialiser = expr.isInitialiser;
    return caller;
  }

  private static Expr.Call checkpointify(Expr expr) {
    Expr.Call caller = new Expr.Call(expr.location,
                                     new Expr.Identifier(expr.location.newIdent("_checkpoint")),
                                     Utils.listOf(expr));
    caller.isInitialiser = expr.isInitialiser;
    return caller;
  }

  protected void test(String code, Object expected) {
    testCounter++;
    _test(code, expected);
  }
  
  protected void _test(String code, Object expected) {
    doTest(code, true, false, false, expected);
    if (!alwaysEvalConsts) {
      doTest(code, false, false, false, expected);
    }
    doTest(code, true, false, true, expected);
    if (!skipCheckpointTests) {
      doTestCheckpoint(Utils.listOf(), code, expected);
    }
    if (replModeEnabled) {
      doTest(code, true, true, false, expected);
      if (!alwaysEvalConsts) {
        doTest(code, false, true, false, expected);
      }
      doTest(code, true, true, true, expected);
    }
  }
  
  protected void test(List<String> classCode, String scriptCode, Object expected) {
    testCounter++;
    doTest(classCode, scriptCode, true, false, false, expected);
    if (!alwaysEvalConsts) {
      doTest(classCode, scriptCode, false, false, false, expected);
    }
    doTest(classCode, scriptCode, true, false, true, expected);
    if (!skipCheckpointTests) {
      doTestCheckpoint(classCode, scriptCode, expected);
    }
    if (replModeEnabled) {
      doTest(classCode, scriptCode, true, true, false, expected);
      if (!alwaysEvalConsts) {
        doTest(classCode, scriptCode, false, true, false, expected);
      }
      doTest(classCode, scriptCode, true, true, true, expected);
    }
    if (runTestsWithAllowHostAccess) {
      boolean savedAllowHostAccess = allowHostAccess;
      Predicate<String> savedAllowHostClassLookup = allowHostClassLookup;
      try {
        allowHostAccess = true;
        allowHostClassLookup = n -> true;
        doTest(classCode, scriptCode, true, false, false, expected);
      }
      finally {
        allowHostAccess = savedAllowHostAccess;
        allowHostClassLookup = savedAllowHostClassLookup;
      }
    }
  }

  protected void testError(String code, String expectedError) {
    testError(code, expectedError, -1);
  }
  
  protected void testError(String code, String expectedError, int numErrors) {
    testError(Utils.listOf(), code, expectedError, numErrors);
  }

  protected void testError(List<String> classCode, String scriptCode, String expectedError) {
    testError(classCode, scriptCode, expectedError, -1);
  }
  
  protected void testError(List<String> classCode, String scriptCode, String expectedError, int numErrors) {
    testCounter++;
    doTestError(classCode, scriptCode, true, false, expectedError, numErrors);
    if (!alwaysEvalConsts) {
      doTestError(classCode, scriptCode, false, false, expectedError, numErrors);
    }

    // Tests in repl mode may have different errors or no errors compared
    // to normal mode when accessing global vars so we can't run tests that
    // generate an error and expect the same results
    //    doTestError(code, true, true, expectedError);
    //    doTestError(code, false, true, expectedError);
  }

  protected void replError(String code, String expectedError) {
    doTestError(Utils.listOf(), code, true, true, expectedError, -1);
  }

  protected void replTest(Object expected, String... code) {
    if (expected instanceof String && ((String) expected).startsWith("#")) {
      expected = new BigDecimal(((String) expected).substring(1));
    }
    try {
      JactlContext jactlContext = JactlContext.create()
                                              .evaluateConstExprs(true)
                                              .replMode(true)
                                              .classAccessToGlobals(classAccessToGlobals)
                                              .debug(debugLevel)
                                              .checkClasses(checkClasses)
                                              .build();

      Map<String, Object> bindings = createGlobals();
      Object              result[] = new Object[1];
      Arrays.stream(code).forEach(scriptCode -> {
        JactlScript compiled = compileScript(scriptCode, jactlContext, packageName, null, bindings);
        result[0]    = compiled.eval(bindings);
      });
      if (expected instanceof Object[]) {
        assertTrue(result[0] instanceof Object[]);
        assertTrue(Arrays.equals((Object[]) expected, (Object[]) result[0]));
      }
      else {
        assertEquals(expected, result[0]);
      }
    }
    catch (Exception e) {
      fail(e);
      e.printStackTrace();
    }
  }

  protected void doTestError(List<String> classCode, String scriptCode, boolean evalConsts, boolean replMode, String expectedError, int numErrors) {
    testVariationCounter++;
    try {
      JactlContext jactlContext = getJactlContext(evalConsts, replMode, false, limitsSet); 
      Map<String, Object> bindings = createGlobals();
      classCode.forEach(code -> compileClass(code, jactlContext, packageName, null, bindings));
      Compiler.eval(scriptCode, jactlContext, packageName, bindings);
      fail("Expected JactlError");
    }
    catch (JactlError e) {
      if (e.getMessage() == null) {
        e.printStackTrace();
        fail("Error: " + e);
      }
      if (numErrors > 0) {
        if (numErrors == 1 && e.getMessage().contains("errors found") ||
            numErrors > 1 && !e.getMessage().contains(numErrors + " errors found")) {
          fail("Number of errors found does not match " + numErrors + ": " + e.getMessage());
        }
      }
      if (!e.getMessage().toLowerCase().contains(expectedError.toLowerCase())) {
        if (e instanceof CompileError) {
          CompileError ce = (CompileError) e;
          ce.getErrors().forEach(e1 -> e1.printStackTrace());
        }
        else {
          e.printStackTrace();
        }
        fail("Message did not contain expected string <" + expectedError + ">. Message=" + e.getMessage());
      }
    }
    catch (AssertionError e) {
      throw e;
    }
    catch (Throwable e) {
      e.printStackTrace();
      fail("Non JactlError: " + e);
    }
  }

  protected Map<String, Object> createGlobals() {
    HashMap<String, Object> map = new HashMap<String, Object>();
    map.putAll(globals);
    return map;
  }

  protected JactlScript compile(String code) {
    JactlContext jactlContext = JactlContext.create()
                                            .evaluateConstExprs(true)
                                            .replMode(true)
                                            .debug(0)
                                            .checkClasses(checkClasses)
                                            .build();
    Map<String, Object> globals = new HashMap<>();
    return Compiler.compileScript(code, jactlContext, globals);
  }

  protected boolean asyncAutoCreate() {
    return JactlContext.create().build().autoCreateAsync();
  }

  @BeforeAll
  public static void initCounter() {
    testCounter = 0;
    testVariationCounter = 0;
  }

  @AfterAll
  public static void displayCounter() {
    System.out.println("Total tests: " + testCounter);
    System.out.println("Total test variations: " + testVariationCounter);
    testCounter = 0;
    testVariationCounter = 0;
  }


}
