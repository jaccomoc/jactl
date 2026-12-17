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

package io.jactl.compiler;

import io.jactl.*;
import io.jactl.Properties;
import io.jactl.runtime.*;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Type;

import java.lang.invoke.MethodType;
import java.lang.reflect.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static io.jactl.JactlType.*;
import static io.jactl.JactlType.BOOLEAN;
import static io.jactl.JactlType.BYTE;
import static io.jactl.JactlType.CLASS;
import static io.jactl.JactlType.DECIMAL;
import static io.jactl.JactlType.DOUBLE;
import static io.jactl.JactlType.FLOAT;
import static io.jactl.JactlType.INT;
import static io.jactl.JactlType.LIST;
import static io.jactl.JactlType.LONG;
import static io.jactl.JactlType.LONG_ARR;
import static io.jactl.JactlType.MAP;
import static io.jactl.JactlType.NUMBER;
import static io.jactl.JactlType.OBJECT_ARR;
import static io.jactl.JactlType.STRING;
import static io.jactl.JactlType.STRING_ARR;
import static io.jactl.JactlType.VOID;
import static io.jactl.TokenType.*;
import static io.jactl.Utils.JACTL_JAVA_INIT;
import static io.jactl.Utils.isNamedArgs;
import static io.jactl.runtime.FunctionDescriptor.NON_TRIVIAL;
import static org.objectweb.asm.Opcodes.NEW;
import static org.objectweb.asm.Opcodes.*;

/**
 * <p>This class is the class that does most of the work from a compilation point of view.
 * It converts the AST for a function/method into byte code.
 * </p>
 * <h2>Type Stack</h2>
 * To compile into byte code we keep track of the type of the objects on the JVM stack
 * with a type stack that tries to mirror what would be on the JVM stack at the point
 * where the code is being generated.
 * <p>
 * Methods with names such as loadConst(), loadVar(), storeVar(), dupVal(), popVal(),
 * etc all manipulate the type stack. There are also other versions of some of these
 * methods that begin with '_' such as _loadConst(), _dupVal(), _popVal() that don't
 * touch the type stack. All methods beginning with '_' leave the type stack unchanged.
 * </p>
 * <b>Note:</b> when generating code that has jump/branches we need to be careful not
 * to have leave additional types on the type stack. For example, consider when we are
 * generating code for something like this:
 * <pre>
 *   arr.length() == 0 ? null : arr[0]</pre>
 * We will generate something like this:
 * <pre>
 *   compile("arr.length() == 0")           // puts boolean onto type stack
 *   Label ifFalse = new Label()
 *   mv.visitJumpInsn(IFEQ, ifFalse)
 *   pop();                                 // pop boolean type off stack
 *   compile("null")                        // pushes ANY onto type stack
 *   Label end = new Label()
 *   mv.visitJumpInsn(GOTO, end)
 *   mv.visitLabel(ifFalse)  //:ifFalse//
 *   compile("arr[0]")                      // pushes ANY onto type stack
 *   mv.visitLabel(end)      //:end//
 * </pre>
 * Now we have two ANY types on the type stack even though at runtime there will only be
 * one value. We need to make sure to pop the extra ANY type off the type stack before
 * continuing:
 * <pre>
 *   pop();
 * </pre>
 * <h2>Local Variables</h2>
 * This class tracks what each local variable slot is being used for.
 * Slot 0 will be the instance ("this") if the method is not a static method. Then
 * the next slots will be for any HeapLocalsthat get passed in each time and then after
 * those the next slots are for the actual method parameters. Local variables then take
 * slots as they are declared and release them at the end of their scope. Temporary
 * slots are allocated and freed as needed.
 * <p>
 * Most types require just one slot but long and double types take two slots. This
 * class tracks the types in each slot and hides the callers having to know how many
 * slots are needed.
 * </p>
 * <h2>Method Invocation</h2>
 * Each function/method will have two versions of the method generated:
 * <ul>
 *   <li>The normal method</li>
 *   <li>A varargs wrapper method that takes care of invocations where not all parameter values
 *       are being passed in and also takes care of named argument handling</li>
 * </ul>
 * <p>When passing methods as values or invoking them "dynamically" (when we don't know the type at
 * compile time) we actually use a JactlMethodHandle. The JactlMethodHandle is generated bound to the varargs
 * wrapper method and not the normal method because we don't know at compile time what the parameter
 * types will be.
 * </p>
 * <p>
 * If the method is an async method (invokes code that is async or potentially async) then we also
 * generate a continuation wrapper method for both the normal method and the varargs wrapper.
 * This continuation wrapper is used when continuing execution after being suspended while waiting
 * for an async operation to complete. Its only job is to extract the parameters from the Continuation
 * object and then invoke the real method (normal or varargs wrapper as appropriate).
 * </p><p>
 * If the function closes over variables declared in an outer scope then these variables are passed
 * in as additional arguments of type HeapLocal and the JactlMethodHandle is bound to these HeapLocals
 * at the time it is created so that the signature of the method handle is always the same.
 * </p>
 * If we look at a concrete example, imagine we have a class X with a single method f() like this:
 * <pre>
 *   class X {
 *     String f(List strings, String separator = '') { strings.join(separator) }
 *   }</pre>
 * We will generate these methods:
 * <pre>
 *   String f(List,String)
 *   Object f$$w(Continuation cont, String source, int offset, Object[] args)</pre>
 * Note that wrapper methods always have the exact same signature, irrespective of the method being
 * wrapped. This means that when invoking them through the method handle we always know what the argument
 * types are:
 * <ul>
 *   <li><b>cont:</b> the Continuation object. This will always be null unless resuming after an async suspend.</li>
 *   <li><b>source:</b> the source code.</li>
 *   <li><b>offset:</b> the offset into the source code where the invocation is (for error reporting).</li>
 *   <li><b>args:</b> the argument values as an Object[]. We also support the args being passed in as a List
 *       in which case args will have length 1 and arg[0] will be the List. Named args are passed in as a Map
 *       and again we detect this by checking for args of length 1 and arg[0] being the Map.</li>
 * </ul>
 * We always pass a Continuation object since we don't know whether the function we will be calling is async
 * or not when invoking via a method handle.
 * <p>The return type of the varargs wrapper function is always of type Object, again because we want to use
 * MethodHandle.invokeExact() for efficient method invocation and the return type is used to determine how
 * to invoke the method.
 * </p><p>
 * If the function is async then we also generate continuation wrapper functions:</p>
 * <pre>
 *   String f(Continuation cont, List strings, String separator)
 *   String f$$c(Continuation cont)    {
 *     return f(cont,cont.localObjects[2],cont.localObject[3]);
 *   }
 *   Object f$$w(Continuation cont, String source, int offset, Object[] args)
 *   Object f$$w$$c(Continuation cont) {
 *     return f$$w(cont,cont.localObjects[2],cont.localObjects[3],cont.localObjects[4]);
 *   }</pre>
 * <p>When invoking a function, we will invoke the actual "normal" function only when we have values for all
 * of its parameters. If there are missing values (due to optional parameters) or if we are invoking via
 * named args invocation then we will invoke the varargs wrapper function instead. If we don't know what
 * function we are invoking at compile time (invoking via a variable or field that contains a method handle)
 * then we invoke using the method handle that will point to a varargs wrapper function.</p>
 */
public class MethodCompiler implements Expr.Visitor<Void>, Stmt.Visitor<Void> {

  final ClassCompiler classCompiler;
  final MethodVisitor mv;
  private final Expr.FunDecl  methodFunDecl;
  private final String        methodName;
  private       int           currentLineNum = 0;
  private       int           continuationVar = -1;
  private       int           sourceVar = -1;
  private       int           offsetVar = -1;
  private       int           longArr = -1;
  private       int           objArr  = -1;
  private       int           globalsVar = -1;    // For when access globals from classes
  
  JactlType     desiredType;        // Used when compiling expressions to indicate the type we are
                                    // about to convert to. For literal values this lets us load a
                                    // constant of the right type to avoid having to do an unnecessary
                                    // runtime conversion

  private List<CompileError>  errors = new ArrayList<>();

  private Label               globalsLabel;
  private Map<String,Integer> globalSlots            = new HashMap<>();
  private List<Label>         asyncLocations         = new ArrayList<>();
  private List<Runnable>      asyncStateRestorations = new ArrayList<>();

  private static final BigDecimal DECIMAL_MINUS_1 = BigDecimal.valueOf(-1);

  LocalTypes stack;

  private Deque<TryCatch>   tryCatches = new ArrayDeque<>();
  private int               nestedTryCatchNullError = 0;
  
  // Static data
  public static final MethodRef STRING_BUFFER_TO_STRING_METHOD = Utils.getMethod(StringBuffer.class, "toString");
  public static final MethodRef STRING_CONCAT_METHOD           = Utils.getMethod(String.class, "concat", String.class);
  public static final MethodRef STRING_LENGTH_METHOD           = Utils.getMethod(String.class, "length");
  public static final MethodRef STRING_CHAR_AT_METHOD          = Utils.getMethod(String.class, "charAt", int.class);
  public static final MethodRef STRING_VALUE_OF_METHOD         = Utils.getMethod(String.class, "valueOf", char.class);
  public static final MethodRef LIST_SIZE_METHOD               = Utils.getMethod(List.class, "size");
  public static final MethodRef LIST_GET_METHOD                = Utils.getMethod(List.class, "get", int.class);
  public static final MethodRef MAP_SIZE_METHOD                = Utils.getMethod(Map.class, "size");
  public static final MethodRef INTEGER_TO_STRING_METHOD       = Utils.getMethod(Integer.class, "toString", int.class);
  public static final MethodRef STRING_JOIN_METHOD             = Utils.getMethod(String.class, "join", CharSequence.class, CharSequence[].class);
  public static final MethodRef BIG_DECIMAL_COMPARE_TO_METHOD  = Utils.getMethod(BigDecimal.class, "compareTo", BigDecimal.class);
  public static final MethodRef OBJECT_GET_CLASS_METHOD        = Utils.getMethod(Object.class, "getClass");
  public static final MethodRef OBJECT_HASH_CODE_METHOD        = Utils.getMethod(Object.class, "hashCode");
  public static final MethodRef CLASS_IS_ARRAY_METHOD          = Utils.getMethod(Class.class, "isArray");
  public static final MethodRef CLASS_IS_ASSIGNABLE_FROM_METHOD= Utils.getMethod(Class.class, "isAssignableFrom", Class.class);
  public static final MethodRef CLASS_GET_CONSTRUCTOR_METHOD   = Utils.getMethod(Class.class, "getConstructor", Class[].class);
  public static final MethodRef CLASS_GET_CLASS_LOADER_METHOD  = Utils.getMethod(Class.class, "getClassLoader");
  public static final MethodRef CONSTRUCTOR_NEW_INSTANCE_METHOD= Utils.getMethod(Constructor.class, "newInstance", Object[].class);
  public static final MethodRef LIST_ADD_METHOD                = Utils.getMethod(List.class, "add", Object.class);
  public static final MethodRef MAP_PUT_METHOD                 = Utils.getMethod(Map.class, "put", Object.class, Object.class);
  public static final MethodRef MAP_GET_METHOD                 = Utils.getMethod(Map.class, "get", Object.class);
  public static final MethodRef ITERATOR_NEXT_METHOD           = Utils.getMethod(Iterator.class, "next");
  public static final MethodRef ITERATOR_HAS_NEXT_METHOD       = Utils.getMethod(Iterator.class, "hasNext");
  public static final MethodRef THROWABLE_GET_MESSAGE_METHOD   = Utils.getMethod(Throwable.class, "getMessage");
  public static final MethodRef BOOLEAN_VALUE_METHOD           = Utils.getMethod(Boolean.class, "booleanValue");
  public static final MethodRef BYTE_VALUE_METHOD              = Utils.getMethod(Byte.class, "byteValue");
  public static final MethodRef CHAR_VALUE_METHOD              = Utils.getMethod(Character.class, "charValue");
  public static final MethodRef SHORT_VALUE_METHOD             = Utils.getMethod(Short.class, "shortValue");
  public static final MethodRef INT_VALUE_METHOD               = Utils.getMethod(Integer.class, "intValue");
  public static final MethodRef LONG_VALUE_METHOD              = Utils.getMethod(Long.class, "longValue");
  public static final MethodRef FLOAT_VALUE_METHOD             = Utils.getMethod(Float.class, "floatValue");
  public static final MethodRef DOUBLE_VALUE_METHOD            = Utils.getMethod(Double.class, "doubleValue");
  public static final MethodRef DOUBLE_COMPARE_METHOD          = Utils.getMethod(Double.class, "compare", double.class, double.class);
  public static final MethodRef NUMBER_BYTE_VALUE_METHOD       = Utils.getMethod(Number.class, "byteValue");
  public static final MethodRef NUMBER_INT_VALUE_METHOD        = Utils.getMethod(Number.class, "intValue");
  public static final MethodRef NUMBER_LONG_VALUE_METHOD       = Utils.getMethod(Number.class, "longValue");
  public static final MethodRef NUMBER_DOUBLE_VALUE_METHOD         = Utils.getMethod(Number.class, "doubleValue");
  public static final MethodRef BIG_DECIMAL_VALUE_OF_LONG_METHOD   = Utils.getMethod(BigDecimal.class, "valueOf", long.class);
  public static final MethodRef BIG_DECIMAL_VALUE_OF_DOUBLE_METHOD = Utils.getMethod(BigDecimal.class, "valueOf", double.class);
  public static final MethodRef BIG_DECIMAL_ADD_METHOD             = Utils.getMethod(BigDecimal.class, "add", BigDecimal.class);
  public static final MethodRef BIG_DECIMAL_SUBTRACT_METHOD        = Utils.getMethod(BigDecimal.class, "subtract", BigDecimal.class);
  public static final MethodRef FIELD_SET_METHOD                   = Utils.getMethod(Field.class, "set", Object.class, Object.class);
  public static final MethodRef FIELD_GET_METHOD                   = Utils.getMethod(Field.class, "get", Object.class);
  public static final MethodRef FIELD_GET_TYPE_METHOD              = Utils.getMethod(Field.class, "getType");
  
  
  MethodCompiler(ClassCompiler classCompiler, Expr.FunDecl funDecl, String methodName, MethodVisitor mv) {
    this.classCompiler = classCompiler;
    this.methodFunDecl = funDecl;
    this.mv = mv;
    this.methodName = methodName;
    this.stack = new LocalTypes(mv, funDecl.isStatic());
  }

  void compile() {
    classCompiler.printNewTrace();
    _compile();

    if (!errors.isEmpty()) {
      if (errors.size() == 1) {
        throw errors.get(0);
      }
      throw new CompileError(errors);
    }

    if (classCompiler.debug(2)) {
//      mv.visitEnd();
//      classCompiler.cv.visitEnd();
    }
    mv.visitMaxs(0, 0);
  }

  void _compile() {
    // Allow room for object instance at idx 0 and optional heap vars array at idx 1.
    // We know we need heap vars array passed to us if our top level access level is
    // less than our current level (i.e. we access vars from one of our parents).
    if (!methodFunDecl.isStatic()) {
      stack.allocateSlot(JactlType.createInstanceType(classCompiler.classDecl.classDescriptor));  // this
    }

    // Allocate slots for heap local vars passed to us as implicit parameters from
    // parent function
    methodFunDecl.heapLocals.values().forEach(varDecl -> defineVar(varDecl));

    // If async or wrapper then allocate slot for the Continuation
    if (methodFunDecl.isWrapper || methodFunDecl.functionDescriptor.isAsync()) {
      continuationVar = stack.allocateSlot(CONTINUATION);
    }
    if (!methodFunDecl.isWrapper && methodFunDecl.functionDescriptor.needsLocation) {
      sourceVar = stack.allocateSlot(STRING);
      offsetVar = stack.allocateSlot(INT);
    }

    // Process parameters in order to allocate their slots in the right order
    methodFunDecl.parameters.forEach(this::compile);

    // Now allocate any additional slot that is needed for parameters that have been
    // converted into heap locals. The original slot will have the stack local value
    // and the second slot will have the HeapLocal with the original value then stored
    // in it.
    for (Stmt.VarDecl p: methodFunDecl.parameters) {
      if (p.declExpr.isHeapLocal && !p.declExpr.isPassedAsHeapLocal) {
        promoteToHeapLocal(p);
      }
    }

    // Check to see if we have been resumed after a suspend
    Label isContinuation = new Label();
    if (methodFunDecl.functionDescriptor.isAsync()) {
      _loadLocal(continuationVar);
      mv.visitJumpInsn(IFNONNULL, isContinuation);
    }

    // Allocate slots for our long[] and Object[] that we will use when saving state during suspension.
    if (methodFunDecl.functionDescriptor.isAsync()) {
      longArr = stack.allocateSlot(LONG_ARR);
      objArr  = stack.allocateSlot(OBJECT_ARR);
    }

    // If timeout or max loop iterations configured then treat each call to a function as a loop iteration
    // (this covers collection pipelines where closures are invoked per element of a list) so check for timeout
    if (classCompiler.context.hasLimits() && !methodFunDecl.isWrapper) {
      loadLocation(methodFunDecl.location);
      invokeMethod(RuntimeState.class, RuntimeState.UPDATE_ITERATION_COUNT, String.class, int.class);
    }
    
    globalsLabel = new Label();
    mv.visitLabel(globalsLabel);

    // If main script method and we need per instance globals then initialise our globals field
    if (methodFunDecl.isScriptMain && (methodFunDecl.isAsync || classCompiler.classDecl.hasFnUsesGlobals || classCompiler.context.replMode)) {
      // FieldAssign globals map to field so we can access it from anywhere
      mv.visitVarInsn(ALOAD, 0);
      mv.visitVarInsn(ALOAD, methodFunDecl.globalsVar());
      mv.visitFieldInsn(PUTFIELD, classCompiler.internalName, Utils.JACTL_GLOBALS_NAME, Utils.MAP_TYPE_DESCRIPTOR);
    }

    if (classCompiler.classDecl.isScriptClass() || classCompiler.context.classAccessToGlobals) {
      // Allocate slot for all globals if using local alias optimisation (and not in repl mode)
      createAliases(true);
    }

    // Compile statements.
    compile(methodFunDecl.block);

    stack.freeSlot(globalsVar);

    Label end = new Label();
    mv.visitLabel(end);
    methodFunDecl.heapLocals.values().forEach(v -> { if (!v.isParam) undefineVar(v, end); });

    if (classCompiler.classDecl.isScriptClass() || classCompiler.context.classAccessToGlobals) {
      // This will call mv.visitLocalVariable() in order to create debug symbols for globals
      undefineAliases();
    }

    if (methodFunDecl.functionDescriptor.isAsync()) {
      mv.visitLabel(isContinuation);      // :isContinuation
      Label defaultLabel = new Label();
      _loadLocal(continuationVar);
      mv.visitFieldInsn(GETFIELD, "io/jactl/runtime/Continuation", "methodLocation", "I");
      Label[] labels = IntStream.range(0, asyncLocations.size()).mapToObj(i -> new Label()).toArray(Label[]::new);
      mv.visitLookupSwitchInsn(defaultLabel,
                               IntStream.range(0, asyncLocations.size()).toArray(),
                               labels);
      for (int i = 0; i < asyncLocations.size(); i++) {
        mv.visitLabel(labels[i]);
        asyncStateRestorations.get(i).run();
        mv.visitJumpInsn(GOTO, asyncLocations.get(i));
      }
      mv.visitLabel(defaultLabel);
      throwError("Internal error: Invalid location in continuation", methodFunDecl.location);
    }

    // Generate debug output for "this"
    if (!methodFunDecl.isStatic()) {
      mv.visitLocalVariable("this", "L" + classCompiler.internalName + ";", null, globalsLabel, end, 0);
    }

    assert stack.isEmpty() : "non-empty stack at end of method " + methodFunDecl.functionDescriptor.implementingMethod + ". Type stack = " + stack;
  }

  private boolean globalAliases() {
    return classCompiler.context.globalAliases();
  }

  /////////////////////////////////////////////

  //= Stmt

  private int indent = 0;

  private Void compile(Stmt stmt) {
    if (stmt == null) {
      return null;
    }
    try {
      if (classCompiler.annotate()) {
        // Annotate output with where we are by loading and immediately popping a string
        _loadConst(Utils.repeat("  ", indent++) + "==> " + stmt.getClass().getName() + "<" + stmt.hashCode() + ">");
        mv.visitInsn(POP);
      }
      return stmt.accept(this);
    }
    finally {
      if (classCompiler.annotate()) {
        _loadConst(Utils.repeat("  ", --indent) + "<== " + stmt.getClass().getName() + "<" + stmt.hashCode() + ">");
        mv.visitInsn(POP);
      }
      classCompiler.printNewTrace();
    }
  }

  @Override public Void visitImport(Stmt.Import stmt) {
    return null;
  }

  @Override public Void visitStmts(Stmt.Stmts stmt) {
    stmt.stmts.forEach(this::compile);
    return null;
  }

  @Override public Void visitBlock(Stmt.Block stmt) {
    // Compile all statements except filter out any parameter statements
    // as they will have already been compiled
    for (Stmt st: stmt.stmts.stmts) {
      if (!isParam(st)) {
        compile(st);
      }
    }

    // Emit description of local variables for debugger
    if (stmt.variables.size() > 0) {
      Label endBlock = new Label();
      mv.visitLabel(endBlock);
      stmt.variables.values().forEach(v -> undefineVar(v, endBlock));
    }
    return null;
  }

  @Override public Void visitVarDecl(Stmt.VarDecl stmt) {
    compile(stmt.declExpr);
    return null;
  }

  @Override public Void visitFunDecl(Stmt.FunDecl stmt) {
    if (stmt.createVar) {
      // Don't create variable to hold method handle when in wrapper function
      // since method handle must point to wrapper and we want variable to be
      // in parent scope of the wrapper function.
      compile(stmt.declExpr);
    }
    return null;
  }

  @Override public Void visitExprStmt(Stmt.ExprStmt stmt) {
    return compile(stmt.expr);
  }

  @Override public Void visitReturn(Stmt.Return stmt) {
    compile(stmt.expr);
    popType();
    return null;
  }

  @Override public Void visitIf(Stmt.If stmt) {
    boolean isAsync = stmt.trueStmt  != null && stmt.trueStmt.isAsync ||
                      stmt.falseStmt != null && stmt.falseStmt.isAsync;
    emitIf(isAsync, IfTest.IS_TRUE,
           () -> {
             desiredType = BOOLEAN;
             compile(stmt.condition);
             convertToBoolean(false, stmt.condition);
           },
           stmt.trueStmt  == null ? null : () -> compile(stmt.trueStmt),
           stmt.falseStmt == null ? null : () -> compile(stmt.falseStmt));
    return null;
  }

  @Override public Void visitWhile(Stmt.While stmt) {
    Runnable checkLoopLimit = () -> {
      if (classCompiler.context.hasLimits()) {
        loadConst(stmt.getLocation().getSource());
        loadConst(stmt.getLocation().getOffset());
        invokeMethod(RuntimeState.class, RuntimeState.UPDATE_ITERATION_COUNT, String.class, int.class);
      }
    };

    stmt.stackDepth = stack.stackDepth();
    stmt.endLoopLabel = new Label();
    if (stmt.isDoUntil) {
      stmt.continueLabel = new Label();
      Label loop = new Label();
      mv.visitLabel(loop);
      checkLoopLimit.run();
      compile(stmt.body);

      mv.visitLabel(stmt.continueLabel);
      compile(stmt.condition);
      convertToBoolean(false, stmt.condition);
      expect(1);
      mv.visitJumpInsn(IFEQ, loop);
      popType();
    }
    else {
      Label loop = new Label();
      mv.visitLabel(loop);
      if (stmt.updates == null) {
        stmt.continueLabel = loop;
      }
      else {
        stmt.continueLabel = new Label();
      }
      compile(stmt.condition);
      convertToBoolean(false, stmt.condition);
      expect(1);
      mv.visitJumpInsn(IFEQ, stmt.endLoopLabel);
      popType();

      checkLoopLimit.run();
      compile(stmt.body);
      if (stmt.updates != null) {
        mv.visitLabel(stmt.continueLabel);
        compile(stmt.updates);
      }
      mv.visitJumpInsn(GOTO, loop);
    }
    mv.visitLabel(stmt.endLoopLabel);
    return null;
  }

  @Override public Void visitClassDecl(Stmt.ClassDecl stmt) {
//    var compiler = new ClassCompiler(classCompiler.source, classCompiler.context, classCompiler.pkg, stmt, classCompiler.sourceName);
//    compiler.compileClass();
    return null;
  }

  @Override public Void visitThrowError(Stmt.ThrowError stmt) {
    mv.visitTypeInsn(NEW, "io/jactl/runtime/RuntimeError");
    pushType(ANY);
    dupVal();
    loadConst(stmt.msg);
    compile(stmt.source);
    compile(stmt.offset);
    expect(5);
    mv.visitMethodInsn(INVOKESPECIAL, "io/jactl/runtime/RuntimeError", "<init>", "(Ljava/lang/String;Ljava/lang/String;I)V", false);
    mv.visitInsn(ATHROW);
    popType(5);
    return null;
  }

  /////////////////////////////////////////////

  //= Expr

  Void compile(Expr expr) {
    if (expr == null) {
      return null;
    }
    try {
      if (expr.location != null && expr.location.isGenerateLineNumber() && expr.location.getLineNum() != currentLineNum && expr.shouldReportLineNumber()) {
        currentLineNum = expr.location.getLineNum();
        Label label = new Label();
        mv.visitLabel(label);
        mv.visitLineNumber(currentLineNum, label);
      }

      if (expr.isConst) {
        if (expr.isResultUsed) {
          Object constVal = desiredType != null ? convertConstTo(expr.constValue, desiredType) : expr.constValue;
          loadConst(constVal);
          if (constVal == null) {
            popType();
            pushType(expr.type);
          }
        }
        desiredType = null;
        return null;
      }

      desiredType = null;
      try {
        if (classCompiler.annotate()) {
          _loadConst(Utils.repeat("  ", indent++) + "==> " + expr.getClass().getName() + "<" + expr.hashCode() + ">");
          mv.visitInsn(POP);
        }
        expr.accept(this);

        if (!expr.isResultUsed) {
          // If result never used then pop is off the stack. Note that VarDecl and VarAssign are
          // special cases since they already check to see whether they should leave something on
          // the stack.
          if (!(expr instanceof Expr.ManagesResult)) {
            popVal();
          }
        }
        return null;
      } finally {
        if (classCompiler.annotate()) {
          _loadConst(Utils.repeat("  ", --indent) + "<== " + expr.getClass().getName() + "<" + expr.hashCode() + ">");
          mv.visitInsn(POP);
        }
      }
    }
    finally {
      classCompiler.printNewTrace();
    }
  }

  private static Object convertConstTo(Object val, JactlType type) {
    if (val == null) {
      return null;
    }
    if (val instanceof Byte && type.isNumeric()) {
      if (type.is(BYTE)) {
        return val;
      }
      val = (int)((byte)val & 0xff);
    }
    switch (type.getType()) {
      case BOOLEAN: return RuntimeUtils.isTruth(val, false);
      case STRING:  return RuntimeUtils._toString(val);
      case INT: {
        if (val instanceof Number) { return ((Number) val).intValue(); }
        return val;
      }
      case BYTE: {
        if (val instanceof Number) { return (byte)(((Number) val).intValue()); }
        return val;
      }
      case LONG: {
        if (val instanceof Number) { return ((Number) val).longValue(); }
        return val;
      }
      case DOUBLE: {
        if (val instanceof Number) { return ((Number) val).doubleValue(); }
        return val;
      }
      case DECIMAL: {
        if (val instanceof Number) { return RuntimeUtils.toBigDecimal((Number) val); }
        return val;
      }
      default: {
        return val;
      }
    }
  }
  
  @Override public Void visitStackCast(Expr.StackCast expr) {
    convertTo(expr.castType, expr, true, expr.location);
    return null;
  }

  @Override public Void visitSwitch(Expr.Switch expr) {
    return SwitchCompiler.visitSwitch(this, expr);
  }

  @Override public Void visitSwitchCase(Expr.SwitchCase expr) {
    return null;
  }
  @Override public Void visitConstructorPattern(Expr.ConstructorPattern expr) { return null; }

  @Override public Void visitExprList(Expr.ExprList expr) {
    expr.exprs.forEach(this::compile);
    return null;
  }

  @Override public Void visitVarDecl(Expr.VarDecl expr) {
    if (expr.type.is(UNKNOWN)) {
      // Special case for "for" statements where no type was declared and we instead
      // are reinitialising an existing var
      compile(expr.initialiser);
      return null;
    }

    if (expr.isParam) {
      defineVar(expr);
      // For byte parameters make sure we turn signed value into unsigned
      if (expr.type.is(BYTE) && !expr.isHeapLocal) {
        loadLocal(expr.slot);
        mv.visitIntInsn(SIPUSH, 255);
        mv.visitInsn(IAND);
        storeLocal(expr.slot);
      }
      return null;     // Nothing else to do since value is already stored for parameters
    }

    if (expr.type.is(FUNCTION) && expr.funDecl != null) {
      // For functions we have to define the var first since it might be used recursively
      defineVar(expr);
      loadBoundMethodHandle(expr.funDecl);
    }
    else {
      if (expr.initialiser != null && !(expr.initialiser instanceof Expr.Noop)) {
        desiredType = expr.type;
        compile(expr.initialiser);
        // No need to cast if null
        if (expr.type.isRef() && expr.initialiser.isNull()) {
          popType();
          pushType(expr.type);
        }
        else {
          castTo(expr.type, expr.initialiser, true, expr.initialiser.location);
        }
      }
      else {
        loadDefaultValue(expr.type);
      }

      // For anything that is not a function we define the variable after the initialiser in case the initialiser
      // has async behaviour. Otherwise the async handling would try to restore a value that doesn't yet exist.
      defineVar(expr);
    }

    if (expr.isGlobal || expr.isField) {
      // Flag it as initialised so we can use slot == -1 as a test for uninitialised vars
      expr.slot = -2;
    }

    // If value of assignment used as implicit return then duplicate value
    // before storing it so value is left on stack
    if (expr.isResultUsed) {
      dupVal();
    }

    if (expr.declLabel == null) {
      mv.visitLabel(expr.declLabel = new Label());
    }
    storeVar(expr);
    return null;
  }

  @Override public Void visitFunDecl(Expr.FunDecl expr) {
    compile(expr.varDecl);
    classCompiler.compileMethod(expr);
    return null;
  }

  @Override public Void visitVarAssign(Expr.VarAssign expr) {
    boolean isConditionalAssign = expr.operator.is(QUESTION_EQUAL);

    // If doing ?= then if rhs is null or throws a NullError we don't perform
    // the assignment
    if (isConditionalAssign && !expr.expr.type.isPrimitive()) {
      Label end = new Label();
      tryCatch(NullError.class, true,
               () -> {
                 // Try block: get rhs value and if not null assign
                 compile(expr.expr);
                 expect(1);

                 Runnable storeValue = () -> {
                   if (expr.isResultUsed) {
                     dupVal();
                   }
                   // If conditional assign then we know by now whether we have a null value or not
                   // so we don't need to check again when checking for type conversion
                   convertTo(expr.identifierExpr.type, null, false, expr.expr.location);
                   storeVar(expr.identifierExpr.varDecl);
                 };

                 // Only need check for null value if not a primitive
                 if (peek().isPrimitive()) {
                   storeValue.run();
                 }
                 else {
                   emitIf(false, IfTest.IS_NULL, () -> dupVal(),
                          () -> {
                            if (!expr.isResultUsed) {
                              popVal();
                            }
                          },
                          () -> storeValue.run());
                 }
               },

               // Catch block: if NullError thrown then don't assign and return
               // null if result needed
               () -> {
                 popVal();          // discard exception
                 if (expr.isResultUsed) {
                   // Need a null value if no value from rhs
                   loadNull(expr.type);
                 }
               });
    }
    else {
      // Normal assignment
      compile(expr.expr);
      if (expr.isResultUsed) {
        dupVal();
      }
      castTo(expr.identifierExpr.type, expr.expr, true, expr.operator);
      storeVar(expr.identifierExpr.varDecl);
    }

    return null;
  }

  @Override public Void visitVarOpAssign(Expr.VarOpAssign expr) {
    // If we have += or -= with a const value then there are optimisations that are possible
    // (especially if local variable of type int).
    if (expr.operator.is(PLUS_EQUAL, MINUS_EQUAL, PLUS_PLUS, MINUS_MINUS) &&
        !expr.identifierExpr.varDecl.isGlobal && expr.expr instanceof Expr.Binary) {
      Expr.Binary binary = (Expr.Binary)expr.expr;
      if (binary.right.isConst) {
        incOrDecVar(false,
                    expr.operator.is(PLUS_EQUAL, PLUS_PLUS),
                    expr.identifierExpr,
                    binary.right.constValue,
                    expr.isResultUsed,
                    expr.operator,
                    expr.type);
        return null;
      }
    }

    loadVar(expr.identifierExpr.varDecl);
    compile(expr.expr);
    if (expr.isResultUsed) {
      dupVal();
    }
    convertTo(expr.identifierExpr.type, expr.expr, true, expr.expr.location);
    storeVar(expr.identifierExpr.varDecl);
    return null;
  }

  @Override public Void visitNoop(Expr.Noop expr) {
    // Nothing to do
    return null;
  }

  @Override public Void visitFieldAssign(Expr.FieldAssign expr) {
    Runnable storeFieldValue = () -> {
      // If we have a user class instance and already know the field
      if (expr.parent.type.is(INSTANCE) && expr.field instanceof Expr.Literal) {
        if (expr.isResultUsed) {
          dupVal();
        }

        String fieldName = ((Expr.Literal)expr.field).value.getStringValue();
        compile(expr.parent);
        if (expr.parent.couldBeNull && expr.accessType.is(QUESTION_DOT,QUESTION_SQUARE)) {
          JactlType fieldType = getFieldType(expr.parent.type, fieldName);
          emitIf(expr.field.isAsync, IfTest.IS_NOTNULL,
                 () -> dupVal(),
                 () -> {
                   swap();
                   convertTo(fieldType, expr.expr, true, expr.expr.location);
                   storeClassField(expr.parent.type.getInternalName(), fieldName, fieldType, false);
                   if (expr.isResultUsed) {
                     box();
                   }
                 },
                 () -> { 
                   popVal(2);
                   if (expr.isResultUsed) {
                     popVal();
                     loadNull(fieldType.boxed());
                   }
          });
        }
        else {
          if (couldBeNull(expr.parent)) {
            boolean createIfMissing = expr.parent instanceof Expr.Binary && ((Expr.Binary) expr.parent).createIfMissing;
            if (createIfMissing && ((Expr.Binary)expr.parent).operator.is(DOT,LEFT_SQUARE)) {
              JactlClassDescriptor classDesc = expr.parent.type.getJactlClassDescriptor();
              throwIfNull("Null value for parent accessing field " + fieldName, expr.location);
            }
            else {
              throwIfNull("Null value for parent accessing field " + fieldName, expr.location);
            }
          }
          swap();

          JactlType fieldType = getFieldType(expr.parent.type, fieldName);
          convertTo(fieldType, expr.expr, true, expr.expr.location);
          storeClassField(expr.parent.type.getInternalName(), fieldName, fieldType, false);
        }
      }
      else
      if (expr.parent.type.is(ARRAY)) {
        storeArrayValue(expr);
        if (!expr.isResultUsed) {
          popVal();
        }
      }
      else {
        box();
        compile(expr.parent);
        if (expr.parent.couldBeNull && expr.accessType.is(QUESTION_DOT,QUESTION_SQUARE)) {
          emitIf(expr.field.isAsync, IfTest.IS_NOTNULL,
                 () -> dupVal(),
                 () -> {
                   compile(expr.field);
                   box();
                   expect(3);
                   storeValueParentField(expr.accessType, expr.field.location, expr.expr.location);
                   box();
                 },
                 () -> { popVal(2); loadNull(expr.type.boxed()); });
        }
        else {
          compile(expr.field);
          box();
          storeValueParentField(expr.accessType, expr.field.location, expr.expr.location);
        }
        if (!expr.isResultUsed) {
          popVal();
        }
      }
    };

    if (expr.assignmentOperator.is(QUESTION_EQUAL)) {
      // Evaluate rhs and leave value,true/false on stack
      // where true means we found a non-null value
      tryCatch(NullError.class, true,
               // Try block:
               () -> {
                 compile(expr.expr);

                 // Only check for null if not primitive
                 if (!peek().isPrimitive()) {
                   expect(1);
                   _dupVal();
                   // If non null then jump to assignment
                   Label haveRhsValue = new Label();
                   Label finish = new Label();
                   mv.visitJumpInsn(IFNONNULL, haveRhsValue);
                   _loadConst(false);
                   mv.visitJumpInsn(GOTO, finish);
                   mv.visitLabel(haveRhsValue);    // :haveRhsValue
                   loadConst(true);
                   mv.visitLabel(finish);
                 }
                 else {
                   loadConst(true);
                 }
               },
               // Catch block:
               () -> {
                 popVal();     // pop exception off stack
                 loadDefaultValue(expr.expr.type);
                 loadConst(false);
               });

      emitIf(expr.isAsync, IfTest.IS_TRUE,
             () -> {},
             () -> {
               // If conditional assign then we know by now whether we have a null value or not
               // so we don't need to check again when checking for type conversion
               convertTo(expr.type, null, false, expr.expr.location);
               storeFieldValue.run();
               if (expr.isResultUsed) {
                 // Just in case our field is a primitive we need to leave a boxed result on stack
                 // to be compatible with non-assigment case when we leave null on the stack
                 box();
               }
             },
             () -> {
               popVal();
               if (expr.isResultUsed) {
                 loadNull(expr.type.boxed());
               }
             });
    }
    else {
      desiredType = expr.type;
      compile(expr.expr);
      convertTo(expr.type, expr.expr, true, expr.expr.location);
      storeFieldValue.run();
    }
    return null;
  }

  @Override public Void visitFieldOpAssign(Expr.FieldOpAssign expr) {
    compile(expr.parent);
    if (expr.parent.couldBeNull && expr.accessType.is(QUESTION_DOT,QUESTION_SQUARE)) {
      emitIf(true, IfTest.IS_NOTNULL,
             () -> dupVal(),
             () -> { _visitFieldOpAssign(expr); if (expr.isResultUsed) { box(); } },
             () -> {
               popVal();
               if (expr.isResultUsed) {
                 loadNull(expr.type.boxed());
               }
             });
    }
    else {
      _visitFieldOpAssign(expr);
    }
    return null;
  }

  private Void _visitFieldOpAssign(Expr.FieldOpAssign expr) {
    JactlType parentType       = expr.parent.type;
    boolean   isField          = parentType.is(INSTANCE, CLASS) && expr.field instanceof Expr.Literal;
    String    fieldName        = isField ? ((Expr.Literal)expr.field).value.getStringValue() : null;
    JactlType fieldType        = isField ? getFieldType(parentType, fieldName) : null;
    boolean   isStatic         = isField ? parentType.getClassDescriptor().getStaticField(fieldName) != null : false;
    boolean   afterResultUsed  = expr.isResultUsed && !expr.isPreIncOrDec;
    boolean   beforeResultUsed = expr.isResultUsed && expr.isPreIncOrDec;
    assert !isStatic : "cannot assign to static field";
    boolean  arrayElem         = !isField && (parentType.is(ARRAY) && expr.accessType.is(LEFT_SQUARE, QUESTION_SQUARE));

    boolean simpleIndex;
    if (isField) {
      simpleIndex = false;
      if (isStatic) {
        popVal();
      }
      else {
        dupVal();
      }
    }
    else {
      simpleIndex = compileIndex(expr.parent, expr.field);
      if (arrayElem) {
        if (!simpleIndex && !peek().is(INT)) {
          box();
          loadLocation(expr.field.location);
          invokeMethod(RuntimeUtils.ARRAY_INDEX_METHOD);
        }
        else {
          unbox(expr.field);
        }
        expect(2);
        // Check for negative index and convert to offset from end
        _dupVal();
        Label NOT_NEGATIVE = new Label();
        mv.visitJumpInsn(IFGE, NOT_NEGATIVE);
        mv.visitInsn(DUP2);
        mv.visitInsn(POP);
        Label NONNULL_PARENT = new Label();
        if (expr.parent.couldBeNull) {
          mv.visitInsn(DUP);
          mv.visitJumpInsn(IFNONNULL, NONNULL_PARENT);
          mv.visitInsn(POP);
          mv.visitJumpInsn(GOTO, NOT_NEGATIVE);
        }
        mv.visitLabel(NONNULL_PARENT);
        mv.visitInsn(ARRAYLENGTH);
        mv.visitInsn(IADD);
        mv.visitLabel(NOT_NEGATIVE);
      }
      else {
        box();
      }
      // Since assignment is +=, -=, etc (rather than just '=' or '?=') we will need parent
      // and field again to get value and to store value so duplicate parent and field on
      // stack to get:
      // ... parent, field, parent, field
      expect(2);
      dupVal2();
    }

    Runnable loadField = () -> {
      if (arrayElem) {
        loadIndexField(expr.parent, expr.accessType, expr.field, parentType, simpleIndex);
      }
      else if (isField) {
        loadClassField(parentType.getInternalName(), fieldName, fieldType, isStatic);
      }
      else {
        loadField(expr.type, expr.accessType, RuntimeUtils.DEFAULT_VALUE, expr.field.location);
      }
    };
    
    if (!isStatic && expr.accessType.is(QUESTION_SQUARE,QUESTION_DOT)) {
      emitIf(true, false, IfTest.IS_NULL,
             () -> {
               swap(!isField);   // swap if not isField
               dupVal();
             },
             () -> {
               // Null parent so pop parent/field values
               popVal(!isField);
               popVal(!isField);
               popVal();
               popVal();
               throwNullError("Cannot convert null value into " + expr.type, expr.expr.location);
             },
             () -> {
               // Not null parent
               swap(!isField);
               expect(isField ? 2 : 3);
               loadField.run();
               box();
               expect(isField ? 2 : 3);
             });
    }
    else {
      if (expr.parent.couldBeNull) {
        swap(!isField);
        throwIfNull("Cannot load field from null parent", expr.parent.location);
        swap(!isField);
      }
      loadField.run();
    }

    int temp = -1;
    if (beforeResultUsed) {
      temp = saveAndDupVal();
    }
    compile(expr.expr);
    if (afterResultUsed && (isField || arrayElem)) {
      temp = saveAndDupVal();
    }
    if (arrayElem) {
      expect(3);
      convertTo(parentType.getArrayElemType(), expr.expr, false, expr.location);
      tryCatch(ArrayIndexOutOfBoundsException.class, false,
               () -> Utils.storeArrayElement(mv, parentType.getArrayElemType()),
               () -> {
                 invokeMethod(THROWABLE_GET_MESSAGE_METHOD);
                 _throwErrorWithString("Array index out of bounds: ", expr.field.location);
               });
      popType(3);
    }
    else if (isField) {
      // Parent ref still on stack from earlier
      convertTo(fieldType, expr.expr, true, expr.location);
      storeClassField(parentType.getInternalName(), fieldName, fieldType, false);
    }
    else {
      storeParentFieldValue(expr.accessType, expr.assignmentOperator.is(PLUS_PLUS,MINUS_MINUS));
      if (!afterResultUsed) {
        popVal();
      }
    }
    if (temp != -1) {
      loadLocal(temp);
    }
    stack.freeSlot(temp);
    return null;
  }

  private int saveAndDupVal() {
    int slot = stack.allocateSlot(peek());
    dupVal();
    storeLocal(slot);
    return slot;
  }
  
  private static TokenType[] numericOperator = new TokenType[] {PLUS, MINUS, STAR, SLASH, PERCENT, PERCENT_PERCENT};
  private static Map<TokenType,MethodRef> methodNames = Utils.mapOf(PLUS, RuntimeUtils.PLUS_METHOD,
                                                                    MINUS, RuntimeUtils.MINUS_METHOD,
                                                                    STAR, RuntimeUtils.MULTIPLY_METHOD,
                                                                    SLASH, RuntimeUtils.DIVIDE_METHOD,
                                                                    PERCENT, RuntimeUtils.MODULO_METHOD,
                                                                    PERCENT_PERCENT, RuntimeUtils.REMAINDER_METHOD);

  @Override public Void visitRegexMatch(Expr.RegexMatch expr) {
    if (expr.string == null) {
      compile(expr.pattern);
      return null;
    }

    compileRegexMatch(expr, () -> compile(expr.string));

    return null;
  }

  void compileRegexMatch(Expr.RegexMatch expr, Runnable compileString) {
    String        exprModifiers  = expr.modifiers;
    boolean       globalModifier = exprModifiers.indexOf(Utils.REGEX_GLOBAL) != -1;
    boolean       captureAsNums  = exprModifiers.indexOf(Utils.REGEX_CAPTURE_NUMS) != -1;    // parse as nums if possible
    String        modifiers      = getStrippedModifiers(exprModifiers);

    // Set captureAsNums flag as necessary
    loadVar(expr.captureArrVarDecl);
    loadConst(captureAsNums);
    storeClassField(MATCHER.getInternalName(), "captureAsNums", BOOLEAN, false);

    compileString.run();
    castToString(expr.string.location);
    loadVar(expr.captureArrVarDecl);
    swap();
    compile(expr.pattern);
    castToString(expr.pattern.location);
    expect(3);
    loadConst(globalModifier);
    loadConst(modifiers);
    loadLocation(expr.operator);
    invokeMethod(RegexMatcher.REGEX_FIND_METHOD);
    if (expr.operator.is(BANG_GRAVE)) {
      _booleanNot();
    }
  }

  private static String getStrippedModifiers(String exprModifiers) {
    String        modifiers = "";
    if (!exprModifiers.isEmpty()) {
      char[] modifierChars = new char[10];
      int idx = 0;
      for (int i = 0; i < exprModifiers.length(); i++) {
        char c = exprModifiers.charAt(i);
        if (c != Utils.REGEX_GLOBAL && c != Utils.REGEX_NON_DESTRUCTIVE && c != Utils.REGEX_CAPTURE_NUMS) {
          modifierChars[idx++] = c;
        }
      }
      modifiers = new String(modifierChars, 0, idx);
    }
    return modifiers;
  }

  @Override public Void visitRegexSubst(Expr.RegexSubst expr) {
    boolean globalModifier = expr.modifiers.indexOf(Utils.REGEX_GLOBAL) != -1;
    boolean captureAsNums  = expr.modifiers.indexOf(Utils.REGEX_CAPTURE_NUMS) != -1;    // parse as nums if possible
    String modifiers = getStrippedModifiers(expr.modifiers);

    compile(expr.string);
    castToString(expr.string.location);
    loadVar(expr.captureArrVarDecl);

    // Set captureAsNums flag as necessary
    dupVal();
    loadConst(captureAsNums);
    storeClassField(MATCHER.getInternalName(), "captureAsNums", BOOLEAN, false);

    swap();
    compile(expr.pattern);
    castToString(expr.pattern.location);

    if (!expr.isComplexReplacement) {
      compile(expr.replace);
      castToString(expr.replace.location);
      expect(4);
      loadConst(globalModifier);
      loadConst(modifiers);
      loadLocation(expr.operator);
      invokeMethod(RegexMatcher.REGEX_SUBSTITUTE_METHOD);
      return null;
    }

    // Complex replacement string so we need to iterate ourselves and re-evaluate the replacement
    // string each time (with the new capture vars)

    // Create a StringBuffer to store result into
    _newInstance(StringBuffer.class);
    int sbVar = stack.allocateSlot(ANY);
    _storeLocal(sbVar);

    // Setup our Matcher and get first result
    expect(3);
    //loadConst(false);     // We are taking care of looping for 'g' flag so tell regexFind not to track position
    loadConst(globalModifier);
    loadConst(modifiers);
    loadLocation(expr.operator);
    invokeMethod(RegexMatcher.REGEX_FIND_METHOD);

    Label done = new Label();
    Label loop = new Label();

    // If replace is async then we need to make sure all stack values are stored before
    // we create loop because invocation will save stack values and next time around the
    // loop it will try to do it again even though stack values no longer exist.
    if (expr.replace.isAsync) {
      // Store stack except for boolean that says whether we matched or not
      stack.convertStackToLocalsExcept(1);
    }
    mv.visitJumpInsn(IFEQ, done);
    popType();
    mv.visitLabel(loop);         // :loop
    compile(expr.replace);
    castToString(expr.replace.location);
    loadVar(expr.captureArrVarDecl);
    swap();
    loadLocal(sbVar);
    mv.visitTypeInsn(CHECKCAST, Utils.STRING_BUFFER_INTERNAL);
    swap();
    invokeMethod(RegexMatcher.APPEND_REPLACEMENT_METHOD);

    // If in loop
    if (globalModifier) {
      loadVar(expr.captureArrVarDecl);
      invokeMethod(RegexMatcher.REGEX_FIND_NEXT_METHOD);
      mv.visitJumpInsn(IFNE, loop);
      popType();
    }

    mv.visitLabel(done);      // :done
    loadVar(expr.captureArrVarDecl);
    loadLocal(sbVar);
    mv.visitTypeInsn(CHECKCAST, Utils.STRING_BUFFER_INTERNAL);
    invokeMethod(RegexMatcher.APPEND_TAIL_METHOD);

    loadLocal(sbVar);
    mv.visitTypeInsn(CHECKCAST, Utils.STRING_BUFFER_INTERNAL);
    invokeMethod(STRING_BUFFER_TO_STRING_METHOD);

    stack.freeSlot(sbVar);
    return null;
  }

  // Map of which opcode to use for common binary operations based on type
  private static final Map<TokenType,List<List<Integer>>> opCodesByOperator = Utils.mapOf(
    PLUS, Utils.listOf(Utils.listOf(IADD), Utils.listOf(LADD), Utils.listOf(DADD), RuntimeUtils.PLUS),
    MINUS, Utils.listOf(Utils.listOf(ISUB), Utils.listOf(LSUB), Utils.listOf(DSUB), RuntimeUtils.MINUS),
    STAR, Utils.listOf(Utils.listOf(IMUL), Utils.listOf(LMUL), Utils.listOf(DMUL), RuntimeUtils.STAR),
    SLASH, Utils.listOf(Utils.listOf(IDIV), Utils.listOf(LDIV), Utils.listOf(DDIV), RuntimeUtils.SLASH),
    PERCENT_PERCENT, Utils.listOf(Utils.listOf(IREM), Utils.listOf(LREM), Utils.listOf(DREM), RuntimeUtils.PERCENT_PERCENT),
    AMPERSAND, Utils.listOf(Utils.listOf(IAND), Utils.listOf(LAND), Utils.listOf(), Utils.listOf()),
    PIPE, Utils.listOf(Utils.listOf(IOR), Utils.listOf(LOR), Utils.listOf(), Utils.listOf()),
    ACCENT, Utils.listOf(Utils.listOf(IXOR), Utils.listOf(LXOR), Utils.listOf(), Utils.listOf()),
    DOUBLE_LESS_THAN, Utils.listOf(Utils.listOf(ISHL), Utils.listOf(LSHL), Utils.listOf(), Utils.listOf()),
    DOUBLE_GREATER_THAN, Utils.listOf(Utils.listOf(ISHR), Utils.listOf(LSHR), Utils.listOf(), Utils.listOf()),
    TRIPLE_GREATER_THAN, Utils.listOf(Utils.listOf(IUSHR), Utils.listOf(LUSHR), Utils.listOf(), Utils.listOf())
  );
  private static final int intIdx = 0;
  private static final int longIdx = 1;
  private static final int doubleIdx = 2;
  private static final int decimalIdx = 3;

  @Override public Void visitBinary(Expr.Binary expr) {
    // If we don't know the type of one of the operands then we delegate to RuntimeUtils.binaryOp
    if (expr.operator.is(numericOperator) && (expr.left.type.is(ANY) || expr.right.type.is(ANY))) {
      // Skip numeric op handling if we know we have string concatenation
      if (!expr.operator.is(PLUS) || !expr.type.is(STRING)) {
        MethodRef method = methodNames.get(expr.operator.getType());
        assert method != null : "unsupported operator type " + expr.operator.getChars();
        if (classCompiler.context.invokeDynamic) {
          compile(expr.left);
          JactlType leftType = peek();
          compile(expr.right);
          JactlType rightType = peek();
          expect(2);
          // Convert byte to short because call site will try to box byte to Byte and since
          // we have unsigned bytes we will get an error during boxing for values over 127
          Function<JactlType,Class> siteArgType = jt -> jt.is(BYTE) ? short.class : jt.classFromType();
          MethodType methodType = MethodType.methodType(Object.class, siteArgType.apply(leftType), siteArgType.apply(rightType));
          Handle bsmHandle = new Handle(H_INVOKESTATIC, Type.getInternalName(InvokeDynamicBootstrap.class), "bootstrapBinaryOp",
                                        "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/String;Ljava/lang/String;IILjava/lang/String;I)Ljava/lang/invoke/CallSite;",
                                        false);
          mv.visitInvokeDynamicInsn(method.methodName, methodType.toMethodDescriptorString(), bsmHandle,
                                    new Handle(H_INVOKESTATIC, Utils.RUNTIME_UTILS_INTERNAL, method.methodName, method.methodDescriptor, false),          
                                    RuntimeUtils.getOperatorType(expr.operator.getType()),
                                    expr.originalOperator == null ? "" : RuntimeUtils.getOperatorType(expr.originalOperator.getType()),
                                    classCompiler.context.minScale,
                                    !insideTryCatchNullError() ? 1 : 0,
                                    expr.location.getSource(),
                                    expr.location.getOffset());
          popType(2);
          pushType(ANY);
          convertTo(expr.type, expr, true, expr.operator);  // Convert to expected type
          return null;
        }
        compile(expr.left);
        box();
        compile(expr.right);
        box();
        expect(2);
        loadConst(RuntimeUtils.getOperatorType(expr.operator.getType()));
        loadConst(expr.originalOperator == null ? null : RuntimeUtils.getOperatorType(expr.originalOperator.getType()));
        loadConst(classCompiler.context.minScale);
        loadConst(!insideTryCatchNullError());
        loadLocation(expr.operator);
        invokeMethod(method);
        convertTo(expr.type, expr, true, expr.operator);  // Convert to expected type
        return null;
      }
    }

    switch(expr.operator.getType()) {
      case QUESTION_COLON: {
        if (expr.isAsync) {
          stack.convertStackToLocals();
        }
        if (expr.left.type.isPrimitive()) {
          desiredType = expr.type;
          compile(expr.left);
          convertTo(expr.type, null, false, expr.left.location);
        }
        else {
          tryCatch(NullError.class, true,
                   () -> {
                     compile(expr.left);
                     popType();
                     pushType(ANY);
                   },
            // pop exception and push null if we get a NullError:
                   () -> {
                     popVal();
                     loadConst(null);
                   });
          Label isNull = new Label();
          expect(1);
          mv.visitInsn(DUP);
          mv.visitJumpInsn(IFNULL, isNull);
          Label end = new Label();
          convertTo(expr.type, expr.left, true, expr.left.location);
          popType();
          mv.visitJumpInsn(GOTO, end);
          mv.visitLabel(isNull);   // :isNull
          mv.visitInsn(POP);
          desiredType = expr.type;
          compile(expr.right);
          convertTo(expr.type, expr.right, true, expr.right.location);
          mv.visitLabel(end);         // :end
        }
        return null;
      }

      case DOUBLE_LESS_THAN: {
        if (expr.type.is(LIST)) {
          //= List << elem
          compile(expr.left);
          compile(expr.right);
          expect(2);
          box();
          loadConst(expr.originalOperator != null && expr.originalOperator.is(DOUBLE_LESS_THAN_EQUAL));
          loadLocation(expr.operator);
          invokeMethod(RuntimeUtils.LIST_ADD_SINGLE_METHOD);
          return null;
        }
        break;
      }

      case PLUS:
      case MINUS: {
        if (expr.operator.is(PLUS)) {
          //= String concatenation
          if (expr.type.is(STRING)) {
            // Look for multiple strings being concatenated and
            // optimise using StringBuilder
            List<Expr> parts = new ArrayList<>();
            gatherStringParts(expr, parts);
            if (parts.size() > 2) {
              mv.visitTypeInsn(NEW, "java/lang/StringBuilder");
              mv.visitInsn(DUP);
              mv.visitMethodInsn(INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "()V", false);
              pushType(STRING_BUILDER);
              for (int i = 0; i < parts.size(); ++i) {
                Expr part = parts.get(i);
                compile(part);
                if (i == 0 && couldBeNull(part)) {
                  throwIfNull("Null operand for left-hand side of String concatenation", part.location);
                }
                expect(2);
                convertToString();
                mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
                popType();
              }
              mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "toString", "()Ljava/lang/String;", false);
              popType();
              pushType(STRING);
              return null;
            }
            compile(expr.left);
            if (couldBeNull(expr.left)) {
              throwIfNull("Null operand for left-hand side of String concatenation", expr.left.location);
            }
            convertToString();
            desiredType = STRING;
            compile(expr.right);
            if (couldBeNull(expr.right)) {
              _dupVal();
              Label NONNULL_ARG2 = new Label();
              mv.visitJumpInsn(IFNONNULL, NONNULL_ARG2);
              _popVal();
              _loadConst("null");
              mv.visitLabel(NONNULL_ARG2);
            }
            convertToString();
            invokeMethod(STRING_CONCAT_METHOD);
            return null;
          }

          //= List + list
          if (expr.type.is(LIST)) {
            compile(expr.left);
            compile(expr.right);
            expect(2);
            box();
            loadConst(expr.originalOperator != null && expr.originalOperator.is(PLUS_EQUAL));
            loadLocation(expr.location);
            invokeMethod(RuntimeUtils.LIST_ADD_METHOD);
            return null;
          }
        }

        //= Map +/- map
        if (expr.type.is(MAP)) {
          compile(expr.left);
          compile(expr.right);
          expect(2);
          loadConst(expr.originalOperator != null && expr.originalOperator.is(PLUS_EQUAL, MINUS_EQUAL));
          loadLocation(expr.operator);
          invokeMethod(expr.operator.is(PLUS) ? RuntimeUtils.MAP_ADD_METHOD : RuntimeUtils.MAP_SUBSTRACT_METHOD);
          return null;
        }
        break;
      }

      case STAR: {
        //= String repeat
        if (expr.type.is(STRING)) {
          desiredType = STRING;
          compile(expr.left);
          convertToString();
          desiredType = INT;
          compile(expr.right);
          convertTo(INT, expr.right, true, expr.right.location);
          expect(2);
          loadConst(!insideTryCatchNullError());
          loadConst(classCompiler.source);
          loadConst(expr.operator.getOffset());
          invokeMethod(RuntimeUtils.STRING_REPEAT_METHOD);
          return null;
        }
        break;
      }

      case DOT:
      case QUESTION_DOT:
      case LEFT_SQUARE:
      case QUESTION_SQUARE: {
        return fieldAccess(expr);
      }

      case INSTANCE_OF:
      case BANG_INSTANCE_OF: {
        //= instanceOf and !instanceOf
        assert expr.right instanceof Expr.TypeExpr;
        compile(expr.left);
        box();
        isInstanceOf(((Expr.TypeExpr) expr.right).typeVal.boxed());
        if (expr.operator.is(BANG_INSTANCE_OF)) {
          _booleanNot();
        }
        return null;
      }

      case IN:
      case BANG_IN: {
        //= in and !in
        compile(expr.left);
        box();
        compile(expr.right);
        expect(2);
        loadConst(expr.operator.is(IN));   // true for in, false for !in
        loadLocation(expr.operator);
        invokeMethod(RuntimeUtils.IN_OPERATOR_METHOD);
        return null;
      }

      case AS: {
        //= as
        if (expr.type.is(BOOLEAN)) {
          desiredType = BOOLEAN;
          compile(expr.left);
          convertToBoolean(false);
          return null;
        }
        if (expr.type.is(STRING)) {
          desiredType = STRING;
          compile(expr.left);
          convertToStringOrNull();
          return null;
        }
        compile(expr.left);
        if (peek().unboxed().is(BOOLEAN, BYTE, INT, LONG, DOUBLE, DECIMAL) && expr.type.is(BOOLEAN, BYTE, INT, LONG, DOUBLE, DECIMAL) ||
            peek().is(ANY, INSTANCE, MAP, LIST) && expr.type.is(INSTANCE)) {
          convertTo(expr.type, expr.left, !peek().isPrimitive(), expr.location);
          return null;
        }
        expect(1);
        box();
        if (expr.type.is(ANY)) {
          // Nothing to do
        }
        else if (expr.type.is(ARRAY)) {
          loadConst(expr.type);
          loadConst(!insideTryCatchNullError());
          loadLocation(expr.location);
          invokeMethod(RuntimeUtils.AS_ARRAY_METHOD);
          checkCast(expr.type);
        }
        else {
          loadConst(!insideTryCatchNullError());
          loadLocation(expr.location);
          switch (expr.type.getType()) {
            case BYTE:    invokeMethod(RuntimeUtils.AS_BYTE_METHOD);    break;
            case INT:     invokeMethod(RuntimeUtils.AS_INT_METHOD);     break;
            case LONG:    invokeMethod(RuntimeUtils.AS_LONG_METHOD);    break;
            case DOUBLE:  invokeMethod(RuntimeUtils.AS_DOUBLE_METHOD);  break;
            case DECIMAL: invokeMethod(RuntimeUtils.AS_DECIMAL_METHOD); break;
            case LIST:    invokeMethod(RuntimeUtils.AS_LIST_METHOD);    break;
            case MAP:     invokeMethod(RuntimeUtils.AS_MAP_METHOD);     break;
            default: throw new IllegalStateException("Internal error: unexpected type " + expr.type);
          }
        }
        return null;
      }
      
      case AMPERSAND_AMPERSAND:
      case PIPE_PIPE: {
        //= Boolean && or ||
        desiredType = BOOLEAN;
        compile(expr.left);
        convertToBoolean(false, expr.left);
        if (expr.right.emitsTryCatch()) {
          stack.convertStackToLocalsExcept(1);
        }
        
        // Look for short-cutting && or || (i.expr. if we already know the result
        // we don't need to evaluate right-hand side)
        if (expr.operator.is(AMPERSAND_AMPERSAND)) {
          // Handle case for &&
          Label isFalse = new Label();
          Label end     = new Label();
          expect(1);
          mv.visitJumpInsn(IFEQ, isFalse);    // If first operand is false
          popType();
          desiredType = BOOLEAN;
          compile(expr.right);
          convertToBoolean(false, expr.right);
          expect(1);
          mv.visitJumpInsn(IFEQ, isFalse);
          popType();
          _loadConst(true);
          mv.visitJumpInsn(GOTO, end);
          mv.visitLabel(isFalse);            // :isFalse
          _loadConst(false);
          mv.visitLabel(end);                // :end
        }
        else {
          // Handle case for ||
          Label end    = new Label();
          Label isTrue = new Label();
          expect(1);
          mv.visitJumpInsn(IFNE, isTrue);
          popType();
          desiredType = BOOLEAN;
          compile(expr.right);
          convertToBoolean(false, expr.right);
          expect(1);
          popType();
          mv.visitJumpInsn(IFNE, isTrue);
          _loadConst(false);
          mv.visitJumpInsn(GOTO, end);
          mv.visitLabel(isTrue);
          _loadConst(true);
          mv.visitLabel(end);
        }
        pushType(BOOLEAN);
        if (expr.type.isBoxed()) {
          box();
        }
        return null;
      }

      case COMPARE: {
        // Compare operator <=>
        JactlType maxType = Utils.maxNumericType(expr.left.type, expr.right.type);
        if (maxType != null || expr.left.type.is(BOOLEAN) && expr.right.type.is(BOOLEAN)) {
          // If we have numeric types or boolean
          if (maxType == null || maxType.is(BYTE,INT)) {
            // There is no ICMP instruction so we turn int and boolean into longs so we can use LCMP
            maxType = LONG;
          }
          desiredType = maxType;
          compile(expr.left);
          convertTo(maxType, expr.left, false, expr.left.location);
          desiredType = maxType;
          compile(expr.right);
          convertTo(maxType, expr.right, false, expr.right.location);
          expect(2);
          switch (maxType.getType()) {
            case DECIMAL: invokeMethod(BIG_DECIMAL_COMPARE_TO_METHOD);                   break;
            case DOUBLE:  invokeMethod(DOUBLE_COMPARE_METHOD);                           break;
            case LONG:    mv.visitInsn(LCMP);     popType(2);   pushType(INT);     break;
            default: throw new IllegalStateException("Internal error: unexpected type " + maxType.getType());
          }
          return null;
        }
        else {
          compile(expr.left);
          box();
          compile(expr.right);
          expect(2);
          box();
          loadLocation(expr.operator);
          invokeMethod(RuntimeUtils.COMPARE_TO_METHOD);
          return null;
        }
      }
    }
      
    // For remaining comparison operators
    if (expr.operator.isBooleanOperator()) {
      // If we don't have primitive types then delegate to RuntimeUtils.booleanOp
      if (!expr.left.type.isPrimitive() || !expr.right.type.isPrimitive()) {
        compile(expr.left);
        box();
        compile(expr.right);
        expect(2);
        box();
        loadConst(RuntimeUtils.getOperatorType(expr.operator.getType()));
        loadLocation(expr.operator);
        invokeMethod(RuntimeUtils.BOOLEAN_OP_METHOD);
        return null;
      }

      // Left with boolean, int, long, double types
      if ((expr.left.type.is(BOOLEAN) || expr.right.type.is(BOOLEAN)) && !expr.left.type.equals(expr.right.type)) {
        // If one type is boolean and the other isn't then we must be doing == or != or === or !== comparison
        // since Resolver would have already given compile error if other type of comparison
        assert expr.operator.is(EQUAL_EQUAL, BANG_EQUAL, TRIPLE_EQUAL, BANG_EQUAL_EQUAL) : "Unexpected operator " + expr.operator + " comparing boolean and non-boolean";
        // Since types are not compatible we already know that they are not equal so pop values and
        // load result
        compile(expr.left);
        compile(expr.right);
        popVal();
        popVal();
        loadConst(expr.operator.is(BANG_EQUAL, BANG_EQUAL_EQUAL));    // true when op is != or !==
        return null;
      }

      // We have two booleans or two numbers (int, byte, long, or double)
      JactlType operandType = expr.left.type.is(DOUBLE) || expr.right.type.is(DOUBLE) ? DOUBLE :
                              expr.left.type.is(LONG)   || expr.right.type.is(LONG)   ? LONG :
                              INT;
      desiredType = operandType;
      compile(expr.left);
      convertTo(operandType, expr.left, false, expr.left.location);
      unbox(expr.left);
      desiredType = operandType;
      compile(expr.right);
      convertTo(operandType, expr.right, false, expr.right.location);
      unbox(expr.right);
      expect(2);
      Label IS_TRUE = new Label();
      if (operandType.is(INT)) {
        // We have INT
        switch (expr.operator.getType()) {
          case EQUAL_EQUAL: case TRIPLE_EQUAL:      mv.visitJumpInsn(IF_ICMPEQ, IS_TRUE);   break;
          case BANG_EQUAL:  case BANG_EQUAL_EQUAL:  mv.visitJumpInsn(IF_ICMPNE, IS_TRUE);   break;
          case LESS_THAN:                           mv.visitJumpInsn(IF_ICMPLT, IS_TRUE);   break;
          case LESS_THAN_EQUAL:                     mv.visitJumpInsn(IF_ICMPLE, IS_TRUE);   break;
          case GREATER_THAN:                        mv.visitJumpInsn(IF_ICMPGT, IS_TRUE);   break;
          case GREATER_THAN_EQUAL:                  mv.visitJumpInsn(IF_ICMPGE, IS_TRUE);   break;
          default:
            throw new IllegalStateException("Internal error: unexpected operator " + expr.operator);
        }
      }
      else {
        mv.visitInsn(operandType.is(LONG) ? LCMP : expr.operator.is(LESS_THAN,LESS_THAN_EQUAL) ? DCMPG : DCMPL);
        switch (expr.operator.getType()) {
          // Turn -1, 0, 1 value into appropriate boolean of 0 or 1
          case EQUAL_EQUAL: case TRIPLE_EQUAL:      mv.visitJumpInsn(IFEQ, IS_TRUE);   break;
          case BANG_EQUAL:  case BANG_EQUAL_EQUAL:  mv.visitJumpInsn(IFNE, IS_TRUE);   break;
          case LESS_THAN:                           mv.visitJumpInsn(IFLT, IS_TRUE);   break;
          case LESS_THAN_EQUAL:                     mv.visitJumpInsn(IFLE, IS_TRUE);   break;
          case GREATER_THAN:                        mv.visitJumpInsn(IFGT, IS_TRUE);   break;
          case GREATER_THAN_EQUAL:                  mv.visitJumpInsn(IFGE, IS_TRUE);   break;
          default:
            throw new IllegalStateException("Internal error: unexpected operator " + expr.operator);
        }
      }
      // False branch
      mv.visitInsn(ICONST_0);
      Label END = new Label();
      mv.visitJumpInsn(GOTO, END);
      mv.visitLabel(IS_TRUE);      // :IS_TRUE
      mv.visitInsn(ICONST_1);
      mv.visitLabel(END);          // :END
      popType(2);
      pushType(BOOLEAN);
      return null;
    }

    // Everything else
    compile(expr.left);
    unbox(expr.left);
    JactlType lhsType = peek();
    if (expr.operator.getType().isBitOperator() && expr.left.type.is(ANY)) {
      // Don't do any conversion yet for bit manipulation ops since if we have ANY we don't know whether
      // we want to do an int or long manipulation yet. We need to box any primitives, however, if result
      // is ANY, since we are going to pass them to RuntimeUtils a bit later
      box();
    }
    else {
      convertTo(expr.type, expr.left, true, expr.left.location);
    }
    compile(expr.right);
    if (!expr.left.type.is(LIST,ANY)) {
      unbox(expr.right);
    }
    if (expr.operator.getType().isBitShift()) {
      if (!expr.left.type.is(LIST, ANY)) {
        assert lhsType.isNumeric();
        if (lhsType.is(INT,BYTE,LONG)) {
          // As per Java, for shift operations if the lhs is int use only bottom 5 bits
          if (!peek().is(INT,BYTE)) {
            convertToLong(expr.right.location);
            _loadConst(lhsType.is(LONG) ? 0x3fL : lhsType.is(INT) ? 0x1fL : 0x7L);
            mv.visitInsn(LAND);
            mv.visitInsn(L2I);
            popType();
            pushType(INT);
          }
          else if (lhsType.is(BYTE)) {
            _loadConst(0x7);
            mv.visitInsn(IAND);
          }
        }
      }
    }
    else {
      convertTo(expr.type, expr.right, true, expr.right.location);
    }

    // If we have a bit operation and we don't know the types yet then delegate to RuntimeUtils
    if (expr.operator.getType().isBitOperator() && expr.type.is(ANY)) {
      expect(2);
      box();  // Box rhs so we can invoke our method
      loadConst(RuntimeUtils.getOperatorType(expr.operator.getType()));
      loadConst(expr.originalOperator != null && expr.originalOperator.getChars().endsWith("="));
      loadConst(!insideTryCatchNullError());
      loadLocation(expr.operator);
      invokeMethod(RuntimeUtils.BIT_OPERATION_METHOD);
      return null;
    }

    Runnable percentOps = () -> {
      expect(2);
      switch (expr.type.getType()) {
        case BYTE: case INT:
          invokeMethod(RuntimeUtils.FLOOR_MOD_INT);
          convertTo(expr.type, expr, false, expr.location);
          break;
        case LONG:            invokeMethod(RuntimeUtils.FLOOR_MOD_LONG);     break;
        case DOUBLE:          invokeMethod(RuntimeUtils.FLOOR_MOD_DOUBLE);   break;
        default: throw new IllegalStateException("Internal error: unexpected type " + expr.type);
      }
    };
    
    boolean isPercent = expr.operator.is(PERCENT);
    
    List<List<Integer>> opCodes = opCodesByOperator.get(expr.operator.getType());
    if (opCodes == null && !isPercent) {
      throw new UnsupportedOperationException("Unsupported operator " + expr.operator.getType());
    }
    else
    if (expr.type.isBoxedOrUnboxed(INT, BYTE, LONG, DOUBLE)) {
      expect(2);
      int index = expr.type.isBoxedOrUnboxed(INT,BYTE) ? intIdx :
                  expr.type.isBoxedOrUnboxed(LONG) ? longIdx
                                                   : doubleIdx;
      Runnable compileOps = isPercent ? percentOps
                                      : () -> {
                                        opCodes.get(index).forEach(op -> mv.visitInsn(op));
                                        popType(2);
                                        if (expr.type.is(BYTE)) {
                                          _loadConst(255);
                                          mv.visitInsn(IAND);
                                        }
                                        pushType(expr.type);
                                      };
      // Check for divide by zero or remainder 0 if int/long (double returns NaN or INFINITY)
      boolean rightMaybeZero = !expr.right.isConst || expr.right.constValue == null || RuntimeUtils.compareTo(expr.right.constValue, 0, "", 0) == 0;
      if (rightMaybeZero && expr.operator.is(SLASH, PERCENT, PERCENT_PERCENT) && !expr.type.isBoxedOrUnboxed(DOUBLE)) {
        _dupVal();
        Label nonZero = new Label();
        if (expr.type.isBoxedOrUnboxed(LONG)) {
          _loadConst(0L);
          mv.visitInsn(LCMP);
        }
        mv.visitJumpInsn(IFNE, nonZero);
        _popVal();
        throwError("Divide by zero error", expr.operator);
        mv.visitLabel(nonZero);
      }
      compileOps.run();
    }
    else
    if (expr.type.is(DECIMAL)) {
      expect(2);
      loadConst(isPercent ? RuntimeUtils.PERCENT : opCodes.get(decimalIdx));
      loadConst(classCompiler.context.minScale);
      loadLocation(expr.operator);
      invokeMethod(RuntimeUtils.DECIMAL_BINARY_OPERATION_METHOD);
    }
    else {
      throw new IllegalStateException("Internal error: unexpected type " + expr.type + " for operator " + expr.operator.getType());
    }
    return null;
  }

  private void gatherStringParts(Expr expr, List<Expr> parts) {
    if (expr instanceof Expr.Binary) {
      Expr.Binary binary = (Expr.Binary) expr;
      if (binary.operator.is(PLUS) && binary.type.is(STRING)) {
        gatherStringParts(binary.left, parts);
        if (binary.right.wasNested) {
          // Don't flatten if expression was surrounded by parentheses
          parts.add(binary.right);
        }
        else {
          gatherStringParts(binary.right, parts);
        }
        return;
      }
    }
    parts.add(expr);
  }
  
  private Void fieldAccess(Expr.Binary expr) {
    if (expr.isFieldAccess) {
      compileFieldAccess(expr);
      return null;
    }

    compile(expr.left);
    JactlType leftType = expr.left.type;
    if (leftType.is(INSTANCE, CLASS)) {
      if (expr.right instanceof Expr.Literal) {
        // We know the type so get the field/method directly.
        // Note: we know that Resolver has already checked for valid field/method name.
        String               name = literalString(expr.right);
        if (leftType.isHostClass()) {
          // For host class field access must return a wrapper handle to the method of that name
          // NOTE: we have checked for existence of method of this name during Resolve phase
          if (leftType.is(CLASS)) {
            loadConst(leftType);
            loadConst(name);
            loadLocation(expr.right.location);
            invokeMethod(RuntimeUtils.LOOKUP_HOST_STATIC_WRAPPER_METHOD);
          }
          else {
            // We alread have parent on stack (if instance method)
            loadConst(name);
            loadNull(OBJECT_ARR);
            loadLocation(expr.right.location);
            invokeMethod(RuntimeUtils.LOOKUP_WRAPPER_METHOD);
          }
          return null;
        }
        JactlClassDescriptor clss = leftType.getJactlClassDescriptor();

        // Check for inner class
        JactlClassDescriptor innerClass = clss.getInnerClass(name);
        if (innerClass != null) {
          return null;
        }

        // Look for a static field
        JactlType fieldType = clss.getStaticField(name);
        if (fieldType != null) {
          Object fieldValue = clss.getStaticFieldValue(name);
          loadConst(fieldValue);
          convertTo(fieldType, expr, fieldValue == null, expr.right.location);
          popType();
          pushType(fieldType);
        }
        else {
          // We need to find the method handle for the given method
          FunctionDescriptor method = clss.getMethod(name);
          if (method == null) {
            // Look for builtin method
            method = classCompiler.context.getFunctions().lookupMethod(leftType.is(CLASS) ? leftType : clss.getInstanceType(), name);
          }
          assert method != null : "could not find method or field called " + name + " for " + leftType;
          // We want the handle to the wrapper method.
          loadWrapperHandle(method, expr);
        }
        return null;
      }

      // Can't determine method/field at compile time so fall through to runtime lookup
      if (leftType.is(CLASS)) {
        // Need to tell runtime what class it is so load class onto stack
        loadConst(leftType);
      }
    }

    box();
    if (expr.isCallee && expr.operator.is(DOT, QUESTION_DOT)) {
      compile(expr.right);
      loadMethodOrField(expr.operator);
    }
    else {
      if (expr.createIfMissing) {
        // If we are lvalue and auto-creating fields then at this point we don't know the type of the parent
        // or the field we are going to create (otherwise we would have set the isFieldAccess flag which handles
        // the case for auto-creation of instance fields where we know the types up front). We have to assume
        // that we might end up invoking an instance initialiser here since parent could be an instance and since
        // we don't know the type we assume that the initialiser could be async so we wrap in appropriate code to
        // handle async invocation.
        if (classCompiler.context.autoCreateAsync()) {
          // This calls loadOrCreateInstanceField which creates way too much code.
          // If we really want to support async during auto-create (which I don't think is needed)
          // then we need to rewrite to generate less code.
          emitIf(true,  // loadOrCreateInstanceField uses try/catch to protect against errors setting field
                 IfTest.IS_TRUE,
                 () -> { dupVal(); isInstanceOf(JactlObject.class); },
                 () -> loadOrCreateInstanceField(expr),
                 () -> {
                   compile(expr.right);
                   loadOrCreateField(expr.operator, expr.type, expr.right.location);
                 });
        }
        else {
          // No async allowed so can revert to loadOrCreateField for all types
          compile(expr.right);
          loadOrCreateField(expr.operator, expr.type, expr.right.location);
        }
      }
      else {
        JactlType parentType = expr.left.type;
        if (expr.operator.is(LEFT_SQUARE,QUESTION_SQUARE) && peek().is(ARRAY,STRING,ANY)) {
          if (expr.left.couldBeNull) {
            if (expr.operator.is(QUESTION_SQUARE)) {
              emitIf(expr.right.isAsync, IfTest.IS_NOTNULL,
                     () -> dupVal(),
                     () -> {
                       boolean simpleIndex = compileIndex(expr.left, expr.right);
                       expect(2);
                       loadIndexField(expr.left, expr.operator, expr.right, parentType, simpleIndex);
                       box();
                     },
                     () -> checkCast(expr.type.boxed()));
              return null;
            }
            else {
              throwIfNull("Cannot retrieve field from null parent", expr.left.location);
            }
          }
          boolean simpleIndex = compileIndex(expr.left, expr.right);
          loadIndexField(expr.left, expr.operator, expr.right, parentType, simpleIndex);
        }
        else {
          if (expr.left.couldBeNull && expr.operator.is(QUESTION_DOT,QUESTION_SQUARE)) {
            emitIf(expr.right.isAsync, IfTest.IS_NOTNULL,
                   () -> dupVal(),
                   () -> {
                     compile(expr.right);
                     expect(2);
                     loadField(expr.type, expr.operator, null, expr.right.location);
                     box();
                   },
                   () -> checkCast(expr.type.boxed()));
          }
          else {
            compile(expr.right);
            loadField(expr.type, expr.operator, null, expr.right.location);
          }
        }
      }
    }
    return null;
  }
  
  private void loadWrapperHandle(FunctionDescriptor method, Expr.Binary expr) {
    // If method is static then we don't need the instance
    if (method.isStaticMethod && expr.left.type.is(INSTANCE)) {
      popVal();
    }
    String handleName = method.isBuiltin ? method.wrapperHandleField : Utils.staticHandleName(Utils.wrapperName(method.name));
    loadClassField(method.getWrapperHandleClassName(), handleName, FUNCTION, true);
    // If not static then bind to instance
    if (!method.isStaticMethod && (method.isBuiltin || !method.isStaticImplementation)) {
      swap();
      invokeMethod(JactlMethodHandle.BIND_TO_METHOD);
    }
  }

  static boolean couldBeNull(Expr expr) {
    // Can't be null if "this" or "super"
    if (expr.isSuper() || expr.isThis()) {
      return false;
    }
    if (expr.isNull()) {
      return true;
    }
    if (expr instanceof Expr.Identifier) {
      Expr.Identifier ident = (Expr.Identifier)expr;
      if (ident.varDecl.isEffectivelyFinal && ident.varDecl.initialiser != null && !couldBeNull(ident.varDecl.initialiser)) {
        return false;
      }
    }
    return expr.couldBeNull;
  }

  private void loadIndexField(Expr parent, Token operator, Expr index, JactlType parentType, boolean simpleIndex) {
    if (parentType.is(ARRAY, STRING)) {
      loadArrElemOrStringChar(parent, index, simpleIndex);
    }
    else {
      if (parentType.is(ANY)) {
        swap();
        dupVal();
        emitIf(false, IfTest.IS_NOTTRUE,
               () -> isInstanceOf(String.class),
               () -> {
                 dupVal();
                 invokeMethod(OBJECT_GET_CLASS_METHOD);
                 invokeMethod(CLASS_IS_ARRAY_METHOD);
               },
               () -> loadConst(true));
        emitIf(false, IfTest.IS_TRUE,
               () -> {},
               () -> {
                 swap();
                 box();
                 loadLocation(operator);
                 invokeMethod(RuntimeUtils.LOAD_ARRAY_FIELD_METHOD);
               },
               () -> {
                 swap();
                 loadField(ANY, operator, null, index.location);
               });
      }
      else {
        loadField(ANY, operator, null, index.location);
      }
    }
  }

  @Override public Void visitTernary(Expr.Ternary expr) {
    emitIf(expr.second.emitsTryCatch() || expr.third.emitsTryCatch(), IfTest.IS_TRUE,
           () -> {
             desiredType = BOOLEAN;
             compile(expr.first);
             convertToBoolean(false, expr.first);
           },
           () -> {
             desiredType = expr.type;
             compile(expr.second);
             convertTo(expr.type, expr.second, true, expr.second.location);
           },
           () -> {
             desiredType = expr.type;
             compile(expr.third);
             convertTo(expr.type, expr.third, true, expr.third.location);
           }
    );
    return null;
  }

  @Override public Void visitPrefixUnary(Expr.PrefixUnary expr) {
    if (expr.operator.is(PLUS_PLUS, MINUS_MINUS)) {
      boolean isInc = expr.operator.is(PLUS_PLUS);
      incOrDec(true, isInc, expr.expr, expr.isResultUsed, expr.operator);
      return null;
    }

    if (expr.operator.is(QUESTION_QUESTION)) {
      if (expr.expr.type.isPrimitive()) {
        compile(expr.expr);
        popVal();
        loadConst(true);
        return null;
      }
      tryCatch(NullError.class, true,
               () -> emitIf(false,
                        IfTest.IS_NOTNULL,
                        () -> compile(expr.expr),
                        () -> loadConst(true),
                        () -> loadConst(false)),
               () -> { popVal(); loadConst(false); });    // pop exception and push false since we had NullError
      return null;
    }

    compile(expr.expr);
    if (!peek().isPrimitive()) {
      unbox(expr.expr);
    }

    switch (expr.operator.getType()) {
      case BANG:    convertToBoolean(true, expr.expr);      break;
      case MINUS:   arithmeticNegate(expr.expr.location);           break;
      case PLUS:    /* Nothing to do for unary plus */              break;
      case GRAVE:   arithmeticNot(expr.expr.location);              break;
      default:
        throw new UnsupportedOperationException("Internal error: unknown prefix operator " + expr.operator.getType());
    }
    if (!expr.isResultUsed) {
      popVal();
    }
    return null;
  }

  @Override public Void visitCast(Expr.Cast expr) {
    desiredType = expr.type;
    compile(expr.expr);
    castTo(expr.type, expr.expr, true, expr.location);
    return null;
  }

  @Override public Void visitPostfixUnary(Expr.PostfixUnary expr) {
    boolean isInc = expr.operator.is(PLUS_PLUS);
    incOrDec(false, isInc, expr.expr, expr.isResultUsed, expr.operator);
    return null;
  }

  @Override public Void visitLiteral(Expr.Literal expr) {
    loadConst(expr.value.getValue());
    if (expr.isNull()) {
      popType();
      pushType(expr.type);
    }
    return null;
  }

  @Override public Void visitListLiteral(Expr.ListLiteral expr) {
    if (expr.isConst) {
      loadClassConstant(expr.constValue);
      return null;
    }

    _newInstance(Utils.JACTL_LIST_INTERNAL);
    pushType(LIST);
    expr.exprs.forEach(entry -> {
      dupVal();
      compile(entry);
      expect(3);
      box();
      invokeMethod(LIST_ADD_METHOD);
      popVal();    // Pop boolean return value of add
    });
    return null;
  }

  @Override public Void visitMapLiteral(Expr.MapLiteral expr) {
    if (expr.isConst) {
      loadClassConstant(expr.constValue);
      return null;
    }

    _newInstance(expr.isNamedArgs ? NamedArgsMap.class : Utils.JACTL_MAP_TYPE);
    pushType(MAP);
    expr.entries.forEach(entry -> {
      dupVal();
      Expr key = entry.first;
      compile(key);
      if (couldBeNull(key)) {
        throwIfNull("Map key must not be null", key.location);
      }
      box();
      compile(entry.second);
      box();
      invokeMethod(MAP_PUT_METHOD);
      popVal();    // Ignore return value from put
    });
    return null;
  }

  @Override public Void visitIdentifier(Expr.Identifier expr) {
    if (expr.varDecl.type.is(CLASS)) {
      // Nothing to do
      //push(expr.type);
      return null;
    }

    final String  name              = expr.identifier.getStringValue();
    final boolean isBuiltinFunction = expr.varDecl.funDecl != null && expr.varDecl.funDecl.functionDescriptor.isBuiltin;
    if (!expr.varDecl.isGlobal && expr.varDecl.slot == -1 && !isBuiltinFunction && !expr.varDecl.isField) {
      throw new CompileError("Forward reference to uninitialised value", expr.location);
    }

    if (isBuiltinFunction) {
      // If we have the name of a built-in function then lookup its method handle
      loadConst(name);
      invokeMethod(RuntimeUtils.LOOKUP_METHOD_HANDLE_METHOD);
    }
    else
    if (name.charAt(0) == '$' && Utils.isDigits(name.substring(1))) {
      loadVar(expr.varDecl);
      // We have a capture var so we need to extract the matching group from the $@ matcher
      loadConst(Integer.parseInt(name.substring(1)));
      invokeMethod(RegexMatcher.REGEX_GROUP_METHOD);
    }
    else {
      loadVar(expr.varDecl);
    }

    // Auto-create if possible for ANY,LIST,MAP, and INSTANCE types
    if (expr.createIfMissing) {
      // If INSTANCE type then we can only auto-create if all fields have defaults
      if (expr.type.is(INSTANCE) && expr.type.getJactlClassDescriptor().getAllMandatoryFields().isEmpty() && !expr.createAsList || expr.type.is(ANY, MAP, LIST)) {
        emitIf(false, IfTest.IS_NULL, this::dupVal,
               () -> {
                 dupType();   // Preserve type
                 popVal();
                 if (expr.type.is(INSTANCE)) {
                   loadDefaultValueOrNewInstance(expr.type, expr.location);
                 }
                 else {
                   invokeMethod(expr.createAsList ? RuntimeUtils.CREATE_LIST_METHOD : RuntimeUtils.CREATE_MAP_METHOD);
                 }
                 dupVal();
                 storeVar(expr.varDecl);
                 popType();
               },
               null);
      }
      else if (expr.type.is(INSTANCE) && !expr.type.getJactlClassDescriptor().getAllMandatoryFields().isEmpty() && !expr.createAsList) {
        throwIfNull("Null value for " + name + ": Cannot auto-create: type " + expr.type.getJactlClassDescriptor().getPrettyName() + " has mandatory field(s) " + String.join(", ", expr.type.getJactlClassDescriptor().getAllMandatoryFields().keySet()), expr.location);
      }
    }

    return null;
  }

  @Override public Void visitLoadParamValue(Expr.LoadParamValue expr) {
    if (expr.paramDecl.isPassedAsHeapLocal) {
      loadLocal(expr.varDecl.slot);
    }
    else {
      loadVar(expr.varDecl);
    }
    return null;
  }

  @Override
  public Void visitExprString(Expr.ExprString expr) {
    if (expr.exprList.size() == 0) {
      loadConst("");
    }
    else
    if (expr.exprList.size() > 1) {
      _loadConst(expr.exprList.size());
      mv.visitTypeInsn(ANEWARRAY, "java/lang/String");
      pushType(STRING_ARR);
      for (int i = 0; i < expr.exprList.size(); i++) {
        dupVal();
        loadConst(i);
        Expr subExpr = expr.exprList.get(i);
        desiredType = STRING;
        compile(subExpr);
        convertToString();
        expect(3);
        mv.visitInsn(AASTORE);
        popType(3);     // pop types for the String[], index, and the value
      }
      loadConst(""); // Join string
      swap();
      invokeMethod(STRING_JOIN_METHOD);
    }
    else {
      desiredType = STRING;
      compile(expr.exprList.get(0));
      convertToString();
    }
    return null;
  }

  @Override public Void visitClosure(Expr.Closure expr) {
    if (!expr.funDecl.isCompiled) {
      classCompiler.compileMethod(expr.funDecl);
      expr.funDecl.isCompiled = true;
    }
    // Find our method handle and put that on the stack
    loadBoundMethodHandle(expr.funDecl);
    return null;
  }

  @Override public Void visitCall(Expr.Call expr) {
    // Check for method call via implicit this
    if (expr.methodCall != null) {
      compile(expr.methodCall);
      return null;
    }
    
    // If we have an explicit function name and exact number of args (or missing args have trivial default
    // values), then we can invoke directly without needing to go through a method handle or via method 
    // wrapper that fills in missing args.
    // The only exception is if there are closed over variables (HeapLocals) that need to be passed to it
    // and those HeapLocals don't exist in our current scope. E.g. when we are invoking another function
    // from within a separate nested function:  def x; def g(){x}; def f(){g()}
    // At the time the body of f is invoking g() it doesn't have direct access to x since it is not itself
    // closing over x and so can't pass it in as a heap local parameter. In this case it will try to get
    // the value of g (the method handle) and invoke g that way.
    boolean isFunctionCall = false;
    FunctionDescriptor functionDescriptor = null;
    Expr.Identifier callee = null;
    Expr.FunDecl funDecl = null;
    if (expr.callee.isFunctionCall()) {
      callee = (Expr.Identifier) expr.callee;
      functionDescriptor = callee.getFuncDescriptor();
      // Can only call directly if in same class or is static method. Otherwise, we need method handle that
      // was bound to its instance. Functions can be in different classes in repl mode where functions are
      // compiled into separate classes every compile step and then stored in global map.
      isFunctionCall = functionDescriptor.isStaticImplementation
                       || functionDescriptor.implementingClassName == null
                       || functionDescriptor.implementingClassName.equals(classCompiler.internalName)
                       || callee.varDecl.isField;
      funDecl = callee.varDecl == null ? null : callee.varDecl.funDecl;
    }
    
    // If we have a final or effectively final closure variable we can call directly without having
    // to go through the MethodHandle.
    if (expr.callee instanceof Expr.Identifier) {
      callee = (Expr.Identifier) expr.callee;
      Expr.VarDecl varDecl = callee.varDecl;
      if ((varDecl.isFinal || varDecl.isEffectivelyFinal) && varDecl.initialiser instanceof Expr.Closure) {
        isFunctionCall = true;
        funDecl = ((Expr.Closure) varDecl.initialiser).funDecl;
        functionDescriptor = funDecl.functionDescriptor;
      }
    }
    
    if (isFunctionCall) {
      Pair<Boolean,List<Expr>> result = validateArgs(expr.args, functionDescriptor, callee.location, funDecl.isInitMethod(), funDecl.returnType);
      expr.validateArgsAtCompileTime = result.first;
      expr.args = result.second;

      if (functionDescriptor.isBuiltin) {
        invokeBuiltinFunction(expr, (JactlFunction)functionDescriptor);
        if (functionDescriptor.returnType.is(ITERATOR) && !expr.isMethodCallTarget) {
          // If Iterator is not going to have another method invoked on it then we need to convert
          // to List since Iterators are not standard Jactl types.
          invokeMaybeAsync(expr.isAsync, ANY, 1, expr.location, () -> {},
                           () -> {
                             loadNullContinuation();
                             invokeMethod(RuntimeUtils.CONVERT_ITERATOR_TO_LIST_METHOD);
                           });
        }
      }
      else {
        // If user defined function we need to take care of HeapLocals
        invokeUserFunction(expr, funDecl, functionDescriptor);
      }
      if (!functionDescriptor.isBuiltin) {
        // If not builtin then we might have reassigned a global var in another script local function
        refreshAliases();
      }
      return null;
    }

    // Invoking via a method handle so we don't know if we have an async function or not and
    // therefore take the conservative approach of assuming it is async
    List<JactlType> stackTypes = new ArrayList<>();
    boolean useInvokeDynamic = classCompiler.context.invokeDynamic && !Utils.isNamedArgs(expr.args);
    invokeMaybeAsync(expr.isAsync, ANY, 0, expr.location,
                     () -> {
                       // Need to get the method handle
                       compile(expr.callee);
                       throwIfNull("Null value for Function", expr.callee.location);
                       convertTo(FUNCTION, expr.callee, true, expr.callee.location);

                       stackTypes.add(FUNCTION);
                       
                       // NOTE: we don't have to passed closed over vars here because the method handle we get
                       //       has already had these values bound to it
                       if (!useInvokeDynamic) {
                         loadNullContinuation();
                         stackTypes.add(CONTINUATION);
                         loadLocation(expr.location);
                         stackTypes.add(STRING);
                         stackTypes.add(INT);
                         // Any arguments will be stored in an Object[]
                         loadArgsAsObjectArr(expr.args);
                       }
                       else {
                         for (int i = 0; i < expr.args.size(); i++) {
                           compile(expr.args.get(i));
                           stackTypes.add(peek());
                         }
                       }
                     },
                     () -> invokeMethodHandle(useInvokeDynamic, stackTypes, expr.location));

    // We don't know if function was script local or not since we invoked
    // via method handle so we need to refresh aliases just in case
    refreshAliases();

    // Since we might be invoking a function that returns an Iterator (def f = x.map; f()), then
    // we need to check that if not immediately invoking another method call (f().each()) we must
    // convert Iterator to List since Iterator is not a standard type.
    if (!expr.isMethodCallTarget) {
      convertIteratorToList(expr.isAsync, expr.location);
    }

    return null;
  }

  private List<Expr> checkForValidArgs(Expr.MethodCall expr, FunctionDescriptor desc) {
    try {
      Pair<Boolean,List<Expr>> validationResult = validateArgs(expr.args, desc, expr.location, false, null);
      return validationResult.first && !isNamedArgs(validationResult.second) ? validationResult.second : null;
    }
    catch (CompileError e) {
      return null;
    }
  }

  private static final boolean USE_PIPELINE_INLINING = Boolean.parseBoolean(System.getProperty("jactl.pipelineInlining", "true")); 
  
  @Override public Void visitMethodCall(Expr.MethodCall expr) {
    if (USE_PIPELINE_INLINING && classCompiler.context.invokeDynamic && PipelineCompiler.inlineable(expr) && !expr.forInIterator) {
      // Check if we have something that looks like it could be a function that acts on an
      // iterator.
      // We can only inline if we are the end function in the pipeline (one that collapses
      // the iteration into a single result) or we are end function and we are not ourselves
      // used as the target for a further method call (possibly for another iterator method
      // that we don't currently inline).

      // We search our parents to find the start of what is potentially a pipeline and try
      // to inline the pipeline for efficiency. We can online inline if every parent that
      // is a method call has a known method name (i.e. not something like x."${a}"() or
      // equivalent) since we don't know if that method might be an iterator method or not.
      // We can't inline part of a pipeline since that changes the semantics by creating
      // intermediate list results and interrupting the iterator chaining.
      List<Expr.MethodCall> pipeline             = new ArrayList<>();
      List<List<Expr>>      args                 = new ArrayList<>();
      Expr                  parent               = expr;
      for (; parent instanceof Expr.MethodCall; parent = ((Expr.MethodCall) parent).parent) {
        Expr.MethodCall methodCallParent = (Expr.MethodCall) parent;
        List<Expr>      convertedArgs;
        if (!methodCallParent.parent.type.isIterable()) {
          break;
        }
        if (!PipelineCompiler.inlineable(methodCallParent)) {
          break;
        }
        if (expr != parent && PipelineCompiler.isTerminating(methodCallParent.methodName)) {
          break;
        }
        if (methodCallParent.methodDescriptor != null) {
          // If not a method that returns iterator then can't inline anything since we don't have an
          // iteration pipeline
          if (parent != expr && !methodCallParent.methodDescriptor.returnType.isIterable()) {
            break;
          }
          convertedArgs = checkForValidArgs(methodCallParent, methodCallParent.methodDescriptor);
          if (convertedArgs == null) {
            break;
          }
        }
        else {
          // We can only inline when we know all the method names at compile time
          if (methodCallParent.methodName == null) {
            break;
          }
          // Check to see if we could have an iterator method
          FunctionDescriptor desc = classCompiler.context.getFunctions().lookupMethod(ITERATOR, methodCallParent.methodName);

          // If not iterator method or method result is not an iterator then we have reached
          // top of the pipeline
          if (desc == null || (parent != expr && !desc.returnType.is(ITERATOR))) {
            break;
          }
          convertedArgs = checkForValidArgs(methodCallParent, desc);
          if (convertedArgs == null) {
            break;
          }
        }
        // Insert at head of list so we maintian invocation order of pipeline
        pipeline.add(0, methodCallParent);
        args.add(0, convertedArgs);
      }

      List<PipelineCompiler.InlineFn> pipelineFns = expr != parent ? PipelineCompiler.createPipeline(pipeline, args, this) : null;
      // If single function in pipeline and function has potentially more efficient direct implementation
      // (e.g. size() for list/maps) then don't inline
      if (expr != parent && !(pipelineFns.size() == 1 && pipelineFns.get(0).canBeDirect())) {
        // If the parent is ANY, we insert a check for the right parent type before executing
        // the inline pipeline and fall back to traditional method invocation if the parent
        // runtime type is not iterable.
        // Any of the inline functions can veto the pipeline at runtime (e.g. skip/limit
        // with negative arguments) so if we have a vetoable function insert a runtime
        // check.
        compile(parent);
        if (peek().is(ANY)) {
          Expr finalParent = parent;
          emitIf(asyncEnabled(), true, IfTest.IS_NULL,
                 () -> {
                   dupVal();
                   invokeMethod(RuntimeUtils.CREATE_ITERATOR_OR_NULL_METHOD);
                   dupVal();
                 },
                 () -> {
                   popVal();
                   pipeline.forEach(this::_visitMethodCall);
                 },
                 () -> {
                   swap();
                   popVal();
                   PipelineCompiler.compilePipeline(finalParent, this, pipeline, pipelineFns);
                 });
        }
        else {
          box();
          if (pipeline.get(0).accessOperator.is(QUESTION_DOT) && parent.couldBeNull) {
            Expr finalParent = parent;
            emitIf(PipelineCompiler.isAsyncPipeline(this, parent, pipelineFns), true, IfTest.IS_NOTNULL,
                   () -> dupVal(),
                   () -> {
                     loadLocation(finalParent.location);
                     invokeMethod(RuntimeUtils.CREATE_ITERATOR_METHOD);
                     PipelineCompiler.compilePipeline(finalParent, this, pipeline, pipelineFns);
                   },
                   () -> checkCast(pipelineFns.get(pipelineFns.size() - 1).expr.type.boxed()));
          }
          else {
            loadLocation(parent.location);
            invokeMethod(RuntimeUtils.CREATE_ITERATOR_METHOD);
            PipelineCompiler.compilePipeline(parent, this, pipeline, pipelineFns);
          }
        }

        return null;
      }
    }
    compile(expr.parent);
    _visitMethodCall(expr);
    return null;
  }

  Void _visitMethodCall(Expr.MethodCall expr) {
    JactlType parentType = expr.parent.type;
    
    // If we know what method to invoke
    if (expr.methodDescriptor != null) {
      invokeMethodDescriptor(expr);
      return null;
    }

    // Check for host class method
    if (parentType.is(CLASS, INSTANCE) && parentType.isHostClass() && !expr.hostClassRuntimeLookup) {
      Class<?> hostClass = parentType.getJavaClass();
      List<JactlType> argTypes = new ArrayList<>(); 
      for (Expr arg : expr.args) {
        argTypes.add(arg.type);
      }
      Method m = expr.hostClassMethod;
      boolean isStatic = Modifier.isStatic(m.getModifiers());
      boolean staticClassAllowed = classCompiler.context.allowHostClassLookup.test(hostClass.getName());
      boolean skipCheck = Modifier.isFinal(hostClass.getModifiers()) && staticClassAllowed;
      if (isStatic && !parentType.is(CLASS)) {
        popVal();
      }
      if (!isStatic && expr.parent.couldBeNull) {
        if (!expr.accessOperator.is(QUESTION_DOT)) {
          throwIfNull("Cannot invoke method on null object", expr.methodNameLocation);
          if (!skipCheck) {
            dupVal();
            loadConst(staticClassAllowed ? hostClass : null);
            loadLocation(expr.methodNameLocation);
            invokeMethod(RuntimeUtils.CHECK_HOST_CLASS2);
          }
          compileAndConvert(expr.args, m.getParameterTypes(), m.isVarArgs());
          invokeAndCatchHostClassMethod(hostClass, m, getTypeFromClass(m.getReturnType()), expr.methodNameLocation);
        }
        else {
          int parentSlot = stack.allocateSlot(parentType);
          dupVal();
          storeLocal(parentSlot);
          compileAndConvert(expr.args, m.getParameterTypes(), m.isVarArgs());
          emitIf(false, IfTest.IS_NULL,
                 () -> loadLocal(parentSlot),
                 () -> {
                   popVal(expr.args.size() + 1);
                   loadConst(null);
                 },
                 () -> {
                   if (!skipCheck) {
                     loadLocal(parentSlot);
                     loadConst(staticClassAllowed ? hostClass : null);
                     loadLocation(expr.methodNameLocation);
                     invokeMethod(RuntimeUtils.CHECK_HOST_CLASS2);
                   }
                   invokeAndCatchHostClassMethod(hostClass, m, getTypeFromClass(m.getReturnType()), expr.methodNameLocation);
                 });
          stack.freeSlot(parentSlot);
        }
      }
      else {
        if (!isStatic && !skipCheck) {
          dupVal();
          loadConst(staticClassAllowed ? hostClass : null);
          loadLocation(expr.methodNameLocation);
          invokeMethod(RuntimeUtils.CHECK_HOST_CLASS2);
        }
        compileAndConvert(expr.args, m.getParameterTypes(), m.isVarArgs());
        invokeAndCatchHostClassMethod(hostClass, m, getTypeFromClass(m.getReturnType()), expr.methodNameLocation);
      }
      return null;
    }

    boolean isAsync = asyncEnabled() && !expr.hostClassRuntimeLookup;
    boolean isStatic = expr.parent.type.is(CLASS);
    
    // Since we couldn't call method directly it means that either we didn't know type of parent at
    // compile time or we couldn't find a method of that name. If we didn't know type of parent we
    // will attempt to get the method handle for the field by doing a method lookup and if no method
    // exists we will assume that there is a field of that name that holds a method handle.
    // Since we invoke through a method handle we don't know whether we are async or not so we assume
    // the worst. If we can, we will use invokeDynamic to bypass the MethodHandle call and invoke
    // the method directly. We fall back to MethodHandle if all else fails.
    if (classCompiler.context.invokeDynamic && !isNamedArgs(expr.args)) {
     // Use invokeDynamic for fast runtime performance after initial bootstrap
      MethodType methodType = getTypeForMethodCall(isStatic, Object.class, expr.args);
      int argCount          = expr.args.size() + (isStatic ? 0 : 1);  // size + target
      Handle bsmHandle      = isStatic ? new Handle(H_INVOKESTATIC, Type.getInternalName(InvokeDynamicBootstrap.class), "bootstrapStaticHostMethod",
                                                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/Class;Ljava/lang/String;II)Ljava/lang/invoke/CallSite;",
                                                    false) 
                                       : new Handle(H_INVOKESTATIC, Type.getInternalName(InvokeDynamicBootstrap.class), "bootstrapMethodOrField",
                                                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/String;II)Ljava/lang/invoke/CallSite;",
                                                    false);
      
      Runnable emitInvokeDynamic = () -> invokeMaybeAsync(isAsync, ANY, isStatic ? 0 : 1, expr.location,
                                                          () -> {
                                                            expr.args.forEach(this::compile);
                                                          },
                                                          () -> {
                                                            expect(argCount);
                                                            if (isStatic) {
                                                              mv.visitInvokeDynamicInsn(expr.methodName, methodType.toMethodDescriptorString(), bsmHandle, Type.getType(expr.parent.type.getJavaClass()), ((Token) expr.methodNameLocation).getSource(), ((Token) expr.methodNameLocation).getOffset(), !insideTryCatchNullError() ? 1 : 0);
                                                            }
                                                            else {
                                                              mv.visitInvokeDynamicInsn(expr.methodName, methodType.toMethodDescriptorString(), bsmHandle, ((Token) expr.methodNameLocation).getSource(), ((Token) expr.methodNameLocation).getOffset(), !insideTryCatchNullError() ? 1 : 0);
                                                            }
                                                            popType(argCount);
                                                            pushType(ANY);
                                                          });

      if (expr.parent.couldBeNull) {
        if (expr.accessOperator.is(DOT)) {
          throwIfNull("Tried to invoke method on null value", expr.methodNameLocation);
          emitInvokeDynamic.run();
        }
        else {
          // Access via QUESTION_DOT
          emitIf(isAsync, IfTest.IS_NOTNULL, () -> dupVal(), () -> emitInvokeDynamic.run(), () -> {});
        }
      }
      else {
        // No need for null check
        emitInvokeDynamic.run();
      }
    }
    else if (isStatic && expr.hostClassRuntimeLookup) { 
      loadConst(expr.parent.type);
      loadConst(expr.methodName);
      loadLocation(expr.methodNameLocation);
      loadArgsAsObjectArr(expr.args);
      invokeMethod(InvokeDynamicBootstrap.INVOKE_STATIC_HOST_METHOD);
      checkCast(expr.type);
    }
    else {
      Runnable invoker = () -> {
        invokeMaybeAsync(isAsync, ANY, 0, expr.location,
                         () -> {
                           loadConst(expr.methodName);
                           loadConst(!expr.parent.type.is(ANY) && !expr.hostClassRuntimeLookup);   // Whether must be field
                           loadConst(expr.accessOperator.is(QUESTION_DOT));   // whether x?.a() or x.a()
                           loadArgsAsObjectArr(expr.args);
                           loadConst(!insideTryCatchNullError());
                           loadLocation(expr.methodNameLocation);
                         },
                         () -> invokeMethod(RuntimeUtils.INVOKE_METHOD_OR_FIELD_METHOD));
      };
      if (expr.accessOperator.is(QUESTION_DOT) && expr.parent.couldBeNull) {
        emitIf(isAsync, true, IfTest.IS_NOTNULL,
               () -> dupVal(), 
               invoker, 
               () -> checkCast(expr.type.boxed()));
      }
      else {
        invoker.run();
      }
    }

    if (!expr.isMethodCallTarget) {
      // If we are not chaining method calls then it is possible that the method we just invoked returned
      // an Iterator and since Iterators are not standard types we need to convert into a List to make the
      // result usable by other code.
      convertIteratorToList(isAsync, expr.location);
    }
    return null;
  }

  private void invokeAndCatchHostClassMethod(Class<?> hostClass, Executable m, JactlType returnType, SourceLocation location) {
    tryCatch(RuntimeException.class, false,
             () -> {
               invokeMethod(hostClass, m, returnType);
               if (m instanceof Method) {
                 if (returnType.is(VOID)) {
                   loadConst(null);
                 }
                 else if (peek().isBoxed()) {
                   JactlType convertedType = Utils.hostToJactlType(peek());
                   emitIf(false, IfTest.IS_NULL,
                          () -> dupVal(),
                          () -> checkCast(convertedType),   // pass null through for boxed types
                          () -> {
                            unboxAlways();
                            convertFromCharShortFloat();
                            box();
                          });
                 }
                 else {
                   convertFromCharShortFloat();
                 }
               }
             },
             () -> {
               int temp = stack.saveInTemp();
               mv.visitTypeInsn(NEW, "io/jactl/runtime/RuntimeError");
               mv.visitInsn(DUP);
               if (m instanceof Constructor) {
                 _loadConst("Error invoking constructor for host class '" + m.getDeclaringClass().getName() + "'");
               }
               else {
                 _loadConst("Error invoking host class method '" + m.getDeclaringClass().getName() + "." + m.getName() + "()'");
               }
               _loadLocation(location);
               mv.visitVarInsn(ALOAD, temp);
               mv.visitMethodInsn(INVOKESPECIAL, "io/jactl/runtime/RuntimeError", "<init>", "(Ljava/lang/String;Ljava/lang/String;ILjava/lang/Throwable;)V", false);
               mv.visitInsn(ATHROW);
               stack.freeSlot(temp);
             });
  }

  private void invokeMethodDescriptor(Expr.MethodCall expr) {
    FunctionDescriptor method = expr.methodDescriptor;
    Expr parent = expr.parent;
    boolean isMethodCallTargetMethod = expr.isMethodCallTarget;
    boolean isAsync = expr.isAsync;
    if (expr.validateArgsAtCompileTime) {
      Pair<Boolean,List<Expr>> result = validateArgs(expr.args, method, expr.leftParen, method.isInitMethod, method.returnType);
      expr.validateArgsAtCompileTime = result.first;
      expr.args = result.second;
    }

    // Check for "super" since we will need to do INVOKESPECIAL if invoking via super
    boolean invokeSpecial = parent.isSuper();

    // For static functions (e.g. built-in functions) use implementing class but for methods use the type
    // of the object we are invoking the method on (this could be a sub-class of the class that the method
    // is actually declared on and will also work if base class has been redefined after instance class
    // was compiled - if we used base class we would get error about "is not assignable" since new base class
    // is not the same as the one that was originally used).
    String methodClass = method.isStaticImplementation ? method.implementingClassName : parent.type.getInternalName();

    // Need to decide whether to invoke the method or the wrapper. If we have exact number
    // of arguments we can invoke the method directly. If we don't have all the arguments
    // (and method allows optional args) then invoke wrapper which will worry about filling
    // missing values. Exception is for built-in methods since we know that the default values
    // will all be simple constants that we generate code for here.
    if (method.isBuiltin && !isNamedArgs(expr.args) || !Utils.isInvokeWrapper(expr.args, expr.validateArgsAtCompileTime, method)) {
      Runnable invoker = () -> {
        invokeMaybeAsync(isAsync, expr.accessOperator.is(QUESTION_DOT) ? method.returnType.boxed() : method.returnType, 0, expr.location,
                         () -> {
                           if (couldBeNull(parent) && !expr.accessOperator.is(QUESTION_DOT)) {
                             throwIfNull("Cannot invoke method " + method.name + "() on null object", expr.methodNameLocation);
                           }
                           if (method.isBuiltin && method.firstArgtype != null) {
                             // If we are calling a "method" that is ANY but we have a primitive then we need to box it
                             if (method.firstArgtype.is(ANY, NUMBER)) {
                               box();
                             }
                             else if (peek().isBoxed() && !method.firstArgtype.isBoxed()) {
                               unboxAlways();
                             }
                           }
                           else if (method.isStaticImplementation && !parent.type.is(CLASS)) {
                             popVal();
                           }

                           if (method.isAsync()) {
                             loadNullContinuation();
                           }
                           if (method.needsLocation) {
                             loadLocation(expr.methodNameLocation);
                           }
                           // Get the args
                           for (int i = 0; i < method.paramCount; i++) {
                             JactlType paramType = method.paramTypes.get(i);
                             if (i < expr.args.size()) {
                               Expr arg = expr.args.get(i);
                               desiredType = paramType;
                               compile(arg);
                               convertTo(paramType, arg, !arg.type.isPrimitive(), arg.location);
                             }
                             else {
                               // Must have simple constant for default value (built-in function or simple default value for user method)
                               Object defaultValue = method.defaultVals[i];
                               assert defaultValue != NON_TRIVIAL;
                               loadConst(defaultValue);
                               if (defaultValue != null) {
                                 convertTo(paramType, null, !peek().isPrimitive(), expr.leftParen);
                               }
                               else {
                                 popType();
                                 pushType(paramType);
                               }
                             }
                           }
                         },
                         () -> {
                           if (methodClass.equals(method.implementingClassName)) {
                             invokeMethod(method, invokeSpecial);
                           }
                           else {
                             invokeMethod(method.isStaticImplementation, invokeSpecial, methodClass, method.implementingMethod,
                                          method.returnType, method.methodParamTypes(), getMethodDescriptor(method.returnType, method.methodParamTypes()));
                           }
                           if (expr.accessOperator.is(QUESTION_DOT)) {
                             box();
                           }
                         });
      };
      if (expr.accessOperator.is(QUESTION_DOT) && expr.parent.couldBeNull) {
        emitIf(asyncEnabled(), true, IfTest.IS_NOTNULL,
               () -> dupVal(),
               invoker,
               () -> checkCast(expr.type.boxed()));
      }
      else {
        invoker.run();
      }
    }
    else {
      // Need to invoke the wrapper
      Runnable invoker = () -> {
        JactlType returnType = method.returnType.boxed();  // use boxed type for wrapper calls since wrappers return Object
        invokeMaybeAsync(isAsync, returnType, 0, expr.location,
                         () -> {
                           if (couldBeNull(parent) && !expr.accessOperator.is(QUESTION_DOT)) {
                             throwIfNull("Cannot invoke method " + method.name + "() on null object", expr.methodNameLocation);
                           }
                           if (!method.isBuiltin && method.isStaticImplementation && !parent.type.is(CLASS)) {
                             popVal();
                           }
                           if (parent.type.isPrimitive()) {
                             box();
                           }
                           if (method.isBuiltin) {
                             loadClassField(method.getWrapperHandleClassName(), method.wrapperHandleField, FUNCTION, true);
                             if (!method.isGlobalFunction && method.isInstanceMethod()) {
                               // Is "method" so bind to parent object
                               swap();
                               invokeMethod(JactlMethodHandle.BIND_TO_METHOD);
                             }
                           }
                           loadNullContinuation();
                           loadLocation(expr.methodNameLocation);
                           loadArgsAsObjectArr(expr.args);
                         },
                         () -> {
                           List<JactlType> paramTypes = Utils.listOf(CONTINUATION, STRING, INT, OBJECT_ARR);
                           if (method.isBuiltin && !method.isGlobalFunction) {
                             paramTypes = RuntimeUtils.concat(method.firstArgtype, paramTypes);
                           }
                           if (method.isBuiltin) {
                             invokeMethodHandle();
                           }
                           else {
                             invokeMethod(method.isStaticImplementation, invokeSpecial, methodClass, method.wrapperMethod, ANY, paramTypes, getMethodDescriptor(ANY, paramTypes));
                           }
                           // Convert Object returned by wrapper back into return type of the function
                           checkCast(returnType);
                         });
      };
      if (expr.accessOperator.is(QUESTION_DOT) && expr.parent.couldBeNull) {
        emitIf(asyncEnabled(), true, IfTest.IS_NOTNULL,
               () -> dupVal(),
               invoker,
               () -> checkCast(expr.type.boxed()));
      }
      else {
        invoker.run();
      }
    }

    // If method was an async built-in and we are in sync mode then check for timeout if timeout configured
    checkTimeout(method, expr.location);

    if (method.returnType.is(ITERATOR) && !expr.isMethodCallTarget) {
      // If Iterator is not going to have another method invoked on it then we need to convert
      // to List since Iterators are not standard Jactl types.
      invokeMaybeAsync(isAsync, ANY, 1, expr.location, () -> {
                       },
                       () -> {
                         loadNullContinuation();
                         invokeMethod(expr.accessOperator.is(QUESTION_DOT) ? RuntimeUtils.CONVERT_ITERATOR_TO_LIST_OR_NULL_METHOD
                                                                           : RuntimeUtils.CONVERT_ITERATOR_TO_LIST_METHOD);
                       });
    }
  }

  @Override public Void visitArrayLength(Expr.ArrayLength expr) {
    compile(expr.array);
    expect(1);
    mv.visitInsn(ARRAYLENGTH);
    popType();
    pushType(INT);
    return null;
  }

  @Override public Void visitArrayGet(Expr.ArrayGet expr) {
    compile(expr.array);
    compile(expr.index);
    expect(2);
    popType(2);
    loadArrayElem(expr.array.type);
    return null;
  }

  @Override public Void visitInvokeFunDecl(Expr.InvokeFunDecl expr) {
    if (!expr.funDecl.isStatic()) {
      loadLocal(0);    // this
    }

    // Load HeapLocals that the function needs. Note that its parent is us so we are
    // loading values from our own local slots that are needed by the function.
    expr.funDecl.heapLocals.values().forEach(p -> loadLocal(p.parentVarDecl.slot));

    if (expr.funDecl.functionDescriptor.isAsync()) {
      loadNullContinuation();
    }

    // Now get the values for all the explicit parameters
    expr.args.forEach(this::compile);

    // Don't need to worry about async behaviour since we are in the wrapper function
    // and this is the very last thing that the wrapper function does. If the real
    // function throws a Continuation then there is no need to continue the wrapper since
    // there is nothing left to do.
    // NOTE: we use INVOKE_SPECIAL for non-static methods since we are inside a wrapper
    // function (and have already done a virtual call to get here) and we want to invoke
    // the method in the local class and not dispatch virtually which could invoke a child
    // class method.
    invokeMethod(expr.funDecl.functionDescriptor, methodParamTypes(expr.funDecl), !expr.funDecl.isStatic());
    return null;
  }

  @Override public Void visitInvokeUtility(Expr.InvokeUtility expr) {
    expr.args.forEach(this::compile);
    invokeMethod(expr.method);
    return null;
  }

  @Override public Void visitForLoopIterableInit(Expr.ForLoopIterableInit expr) {
    desiredType = expr.type;
    compile(expr.initExpr);
    convertTo(expr.type, expr.initExpr, expr.initExpr.couldBeNull, expr.initExpr.location);
    return null;
  }

  @Override public Void visitForLoopIteratorInit(Expr.ForLoopIteratorInit expr) {
    if (expr.iterableVarDecl.type.is(ARRAY)) {
      loadConst(0);
    }
    else {
      loadLocal(expr.iterableVarDecl.slot);
      box();
      invokeMethod(RuntimeUtils.CREATE_ITERATOR_NULLABLE_METHOD);
    }
    return null;
  }

  @Override public Void visitForLoopIterNext(Expr.ForLoopIterNext expr) {
    if (expr.iterableVarDecl.type.is(ARRAY)) {
      loadLocal(expr.iterableVarDecl.slot);
      loadLocal(expr.iteratorVarDecl.slot);
      unsafeLoadElem(expr.iterableVarDecl.type, expr.location);
      mv.visitIincInsn(expr.iteratorVarDecl.slot, 1);
    }
    else {
      invokeMaybeAsync(expr.isAsync, ANY, 0, expr.location,
                       () -> loadLocal(expr.iteratorVarDecl.slot),
                       () -> invokeMethod(ITERATOR_NEXT_METHOD));
    }
    return null;
  }

  @Override public Void visitForLoopIterHasNext(Expr.ForLoopIterHasNext expr) {
    if (expr.iterableVarDecl.type.is(ARRAY)) {
      _loadLocal(expr.iteratorVarDecl.slot);
      if (expr.iterableVarDecl.initialiser.isConst) {
        _loadConst(((List)expr.iterableVarDecl.initialiser.constValue).size());
      }
      else {
        _loadLocal(expr.iterableVarDecl.slot);
        mv.visitInsn(ARRAYLENGTH);
      }
      mv.visitInsn(ISUB);
      // Now if i < length we will have a negative value on stack so convert negative values to 1
      // and everything else to 0
      mv.visitInsn(ICONST_M1);      // -1 but bottom 5 bits used so really 31
      mv.visitInsn(IUSHR);          // (i - length) >>> 31
      pushType(BOOLEAN);
    }
    else {
      invokeMaybeAsync(expr.isAsync, BOOLEAN, 0, expr.location,
                       () -> loadLocal(expr.iteratorVarDecl.slot),
                       () -> invokeMethod(ITERATOR_HAS_NEXT_METHOD));
    }
    return null;
  }


  @Override public Void visitReturn(Expr.Return returnExpr) {
    desiredType = returnExpr.returnType;
    compile(returnExpr.expr);
    castTo(returnExpr.returnType, returnExpr.expr, true, returnExpr.expr.location);
    emitReturn(returnExpr.returnType);
    popType();
    pushType(ANY);
    return null;
  }

  @Override public Void visitBreak(Expr.Break stmt) {
    // Pop off any additional stack elements to get back to where stack was at time of while loop
    _popVal(stack.stackDepth() - stmt.whileLoop.stackDepth);
    mv.visitJumpInsn(GOTO, stmt.whileLoop.endLoopLabel);
    pushType(BOOLEAN);
    return null;
  }

  @Override public Void visitContinue(Expr.Continue stmt) {
    // Pop off any additional stack elements to get back to where stack was at time of while loop
    _popVal(stack.stackDepth() - stmt.whileLoop.stackDepth);
    mv.visitJumpInsn(GOTO, stmt.whileLoop.continueLabel);
    pushType(BOOLEAN);
    return null;
  }

  @Override public Void visitPrint(Expr.Print expr) {
    loadLocation(expr.location);
    desiredType = STRING;
    compile(expr.expr);
    convertToString();
    invokeMethod(expr.newLine ? RuntimeUtils.PRINTLN_METHOD : RuntimeUtils.PRINT_METHOD);
    return null;
  }

  @Override public Void visitDie(Expr.Die expr) {
    desiredType = STRING;
    compile(expr.expr);
    convertToString();
    loadLocation(expr.dieToken);
    invokeMethod(RuntimeUtils.DIE_METHOD);
    return null;
  }

  @Override public Void visitEval(Expr.Eval expr) {
    invokeMaybeAsync(asyncEnabled(), ANY, 0, expr.location,
                     () -> {
                       loadNull(CONTINUATION);
                       compile(expr.script);
                       castToString(expr.script.location);
                       if (expr.globals != null) {
                         compile(expr.globals);
                         castToMap(expr.globals.location);
                       }
                       else {
                         loadNull(MAP);
                       }
                       // Need to get our JactlContext from our class loader so pass in our class loader
                       //   this.getClass().getClassLoader();
                       loadLocal(0);
                       invokeMethod(OBJECT_GET_CLASS_METHOD);
                       invokeMethod(CLASS_GET_CLASS_LOADER_METHOD);
                     },
                     () -> {
                       invokeMethod(RuntimeState.INCREMENT_EVAL_NESTING);
                       invokeMethod(RuntimeUtils.EVAL_SCRIPT_METHOD);
                     });
    invokeMethod(RuntimeState.DECREMENT_EVAL_NESTING);
    return null;
  }

  @Override public Void visitBlock(Expr.Block expr) {
    compile(expr.block);
    return null;
  }

  @Override public Void visitInvokeNew(Expr.InvokeNew expr) {
    JactlType type          = expr.type;
    int       maybeNegative = 0;
    for (Expr dim: expr.dimensions) {
      if (!compilePositiveInt(dim)) maybeNegative++;
    }
    if (maybeNegative == 0) {
      // Guaranteed that all dimensions are positive
      newInstance(expr.type, expr.dimensions.size(), expr.callInit, expr.args, expr.leftParen);
    }
    else {
      // Might have a negative dimension so wrap in try/catch
      tryCatch(NegativeArraySizeException.class, false,
               () -> newInstance(expr.type, expr.dimensions.size(), expr.callInit, expr.args, expr.leftParen),
               () -> {
                 invokeMethod(THROWABLE_GET_MESSAGE_METHOD);
                 throwErrorWithStringOrNull("Array size cannot be negative", expr.location);
               });
    }
    return null;
  }

  @Override public Void visitClassPath(Expr.ClassPath expr) {
    return null;
  }

  @Override public Void visitDefaultValue(Expr.DefaultValue expr) {
    loadDefaultValue(expr.type);
    return null;
  }

  @Override public Void visitInstanceOf(Expr.InstanceOf expr) {
    compile(expr.expr);
    expect(1);
    mv.visitTypeInsn(INSTANCEOF, expr.className);
    popType();
    pushType(BOOLEAN);
    return null;
  }

  @Override public Void visitConvertTo(Expr.ConvertTo expr) {
    int sourceSlot = ((Expr.Identifier) expr.source).varDecl.slot;
    int           offsetSlot = ((Expr.Identifier) expr.offset).varDecl.slot;
    LocalLocation location   = new LocalLocation(sourceSlot, offsetSlot);
    compile(expr.expr);
    convertToInstance(expr.varType, expr.expr, expr.expr.location, location);
    return null;
  }

  @Override public Void visitTypeExpr(Expr.TypeExpr expr) {
    return null;
  }

  @Override public Void visitInvokeInit(Expr.InvokeInit expr) {
    FunctionDescriptor initMethod = expr.classDescriptor.getInitMethod();
    invokeMaybeAsync(initMethod.isAsync(), expr.type, 0, expr.location,
                     () -> {
                       loadLocal(0);    // this

                       if (initMethod.isAsync()) {
                         loadNullContinuation();
                       }

                       // Now get the values for all the explicit parameters
                       expr.args.forEach(this::compile);
                     },
                     () -> {
                       invokeMethod(initMethod, expr.invokeSpecial);
                     }
    );

    return null;
  }

  @Override public Void visitCheckCast(Expr.CheckCast expr) {
    compile(expr.expr);
    checkCast(expr.type);
    return null;
  }

  @Override public Void visitSpecialVar(Expr.SpecialVar expr) {
    switch (expr.name.getStringValue()) {
      case Utils.SOURCE_VAR_NAME: loadLocal(sourceVar); break;
      case Utils.OFFSET_VAR_NAME: loadLocal(offsetVar); break;
      default: throw new IllegalStateException("Internal error: unknown special var " + expr.name.getStringValue());
    }
    return null;
  }

  ///////////////////////////////////////////////////////////////

  /**
   * For built-in functions that are async, we add a check for a timeout since these functions are
   * the ones likely to cause us to exceed our time budget. We only check functions that actually
   * block so we ignore async functions that are async only because they might be passed an async
   * argument (e.g. list.map{ sleep(1) }).
   * NOTE: We only check if we are in sync mode because we already have a check in 
   * JactlContext.resumeExecution() that covers the cases for async mode.
   * @param func      the FunctionDescriptor being invoked
   * @param location  the location of the call
   */
  private void checkTimeout(FunctionDescriptor func, Location location) {
    if (!classCompiler.context.isAsync && classCompiler.context.maxExecutionTimeMs >= 0 && func.isBlocking()) {
      loadLocation(location);
      invokeMethod(RuntimeState.CHECK_TIMEOUT_METHOD);
    }
  }

  // Return true if we can guarantee expression evaluates to positive integer
  private boolean compilePositiveInt(Expr expr) {
    boolean isDefinitelyPositive = false;
    if (expr.isConst) {
      Object value = expr.constValue;
      if (value instanceof Number) {
        long lval = ((Number)value).longValue();
        if (lval < 0) {
          throw new CompileError("Array size cannot be negative: " + value, expr.location);
        }
        if (Properties.ENFORCE_LIMITS && lval > Properties.MAX_LIST_SIZE) {
          throw new CompileError("Array size " + lval + " exceeds maximum size of " + Properties.MAX_LIST_SIZE, expr.location);
        }
        loadConst((int)lval);
        isDefinitelyPositive = true;
        return isDefinitelyPositive;
      }
    }
    compile(expr);
    if (!peek().is(INT) || Properties.ENFORCE_LIMITS) {
      box();
      loadLocation(expr.location);
      invokeMethod(RuntimeUtils.ARRAY_SIZE_METHOD);
      isDefinitelyPositive = true;
    }
    return isDefinitelyPositive;
  }

  void convertIteratorToList(boolean isAsync, Token location) {
    dupVal();
    emitIf(isAsync, IfTest.IS_TRUE,
           () -> isInstanceOf(ITERATOR),
           () -> invokeMaybeAsync(isAsync, ANY, 1, location, () -> {},
                                  () -> {
                                    expect(1);
                                    loadNullContinuation();
                                    invokeMethod(RuntimeUtils.CONVERT_ITERATOR_TO_LIST_METHOD);
                                    popType();
                                    pushType(ANY);   // Don't know if call occurs so we still have to assume ANY
                                  }),
           null);
  }

  /**
   * Expect value on stack.
   * Convert to given instance type (varType) if value is instance of child class or is a map.
   * @param varType                the instance type to convert to
   * @param expr                   expr which has already been compiled with value on stack
   * @param compileTimeLocation    compile time location (for compile time errors)
   * @param runtimeLocation        runtime location (for runtime errors)
   */
  private void convertToInstance(JactlType varType, Expr expr, Location compileTimeLocation, SourceLocation runtimeLocation) {
    // Value of current type on stack
    JactlType valueType = peek();

    if (valueType.is(INSTANCE) && valueType.isCastableTo(varType)) { return; }  // We have a compatible instance type
    if (expr != null && expr.isNull())                             { return; }  // Null is valid for an Instance

    if (!valueType.is(ANY, MAP)) {
      throw new CompileError("Cannot convert from type " + valueType + " to " + varType, compileTimeLocation);
    }

    Label skipInit = new Label();
    int temp = stack.saveInTemp();

    FunctionDescriptor method = varType.isJactlClass() ? varType.getJactlClassDescriptor().getMethod(Utils.JACTL_INIT) : null;
    
    if (method == null && !valueType.is(ANY)) {
      error("Cannot convert from type " + valueType + " to " + varType, compileTimeLocation);
      return;
    }

    invokeMaybeAsync(method != null && method.isAsync(), ANY, 0, compileTimeLocation,
                     () -> {
                       if (valueType.is(ANY)) {
                         // If we don't know type at compile time then check for types at runtime
                         _loadLocal(temp);
                         mv.visitJumpInsn(IFNULL, skipInit);  // null is allowed as a valid value
                         _loadLocal(temp);
                         mv.visitTypeInsn(INSTANCEOF, varType.getInternalName());
                         mv.visitJumpInsn(IFNE, skipInit);
                         if (method == null) {
                           // Object cannot be constructed from a Map of fields
                           _loadLocal(temp);
                           _throwWithClassName(" cannot be cast to " + varType.getPackagedName(), runtimeLocation);
                         }
                         else {
                           _loadLocal(temp);
                           mv.visitInsn(DUP);
                           mv.visitTypeInsn(INSTANCEOF, Type.getInternalName(Map.class));
                           _throwIfFalseWithClassName(" cannot be cast to " + varType.getPackagedName(), runtimeLocation);
                           mv.visitInsn(POP);
                         }
                       }
                       if (method != null) {
                         newInstance(varType);
                         loadNullContinuation();   // wrapper functions always have continuation
                         loadLocation(runtimeLocation);
                         _loadConst(1);
                         mv.visitTypeInsn(ANEWARRAY, "java/lang/Object");
                         pushType(OBJECT_ARR);
                         dupVal();
                         loadConst(0);
                         loadLocal(temp);
                         mv.visitInsn(AASTORE);
                         popType(3);  // arr + index + value
                       }
                     },
                     () -> {
                       // Note: wrapper always has continuation since when invoking as a handle we have
                       // no idea about whether it is async or not.
                       if (method != null) {
                         List<JactlType> paramTypes = Utils.listOf(CONTINUATION, STRING, INT, OBJECT_ARR);
                         invokeMethod(false, false, method.implementingClassName, method.wrapperMethod, ANY,
                                      paramTypes, getMethodDescriptor(ANY, paramTypes));
                       }
                       else {
                         loadLocal(temp);
                       }
                     });
    storeLocal(temp);
    
    mv.visitLabel(skipInit);                      // :noInitMethod
    loadLocal(temp);
    checkCast(varType);
    stack.freeSlot(temp);
  }

  private static String literalString(Expr expr) {
    return ((Expr.Literal) expr).value.getValue().toString();
  }

  private void compileFieldAccess(Expr.Binary expr) {
    // Generate a list of our parent nodes from current node up to top most one
    ArrayList<Expr.Binary> nodes = new ArrayList<Expr.Binary>();
    for (Expr node = expr;
         node instanceof Expr.Binary && ((Expr.Binary)node).isFieldAccess;
         node = ((Expr.Binary)node).left) {
      nodes.add((Expr.Binary)node);
    }
    Expr.Binary leftMost = nodes.get(nodes.size() - 1);
    // For left most field compile parent and save its value in case we need it once null value found
    compile(leftMost.left);
    if (couldBeNull(leftMost.left) && !leftMost.operator.is(QUESTION_DOT, QUESTION_SQUARE)) {
      throwIfNull("Trying to access field/element of null object", leftMost.operator);
    }
    boolean     checkForNull = false;
    Expr.Binary lastNode     = leftMost;
    for (ListIterator<Expr.Binary> iter = nodes.listIterator(nodes.size()); iter.hasPrevious(); ) {
      Expr.Binary node = iter.previous();
      if (checkForNull && !node.operator.is(QUESTION_DOT, QUESTION_SQUARE)) {
        throwIfNull("Trying to access field/element of null object", node.operator);
      }
      if (node.right.isSuper()) {
        continue;
      }
      String               fieldName   = literalString(node.right);
      JactlClassDescriptor parentClass = node.left.type.getJactlClassDescriptor();
      JactlType            childType   = parentClass.getField(fieldName);
      // Can only create if createIfMissing flag set and if there are no mandatory fields (i.expr. init method
      // has 0 parameters).
      boolean createIfMissing = node.createIfMissing; // !(childType.is(INSTANCE) && childType.getJactlClassDescriptor().getInitMethod().paramCount > 0);
      boolean mayBeNull = createIfMissing && node.operator.is(QUESTION_DOT, QUESTION_SQUARE) && couldBeNull(node.left);
      checkForNull = !createIfMissing || mayBeNull;
      JactlType fieldType   = parentClass.getField(fieldName);
      boolean isStatic = fieldType == null;
      if (isStatic) {
        fieldType = parentClass.getStaticField(fieldName);
      }
      assert fieldType != null : "could not find field '" + fieldName + "' for " + JactlType.createClass(parentClass);
      JactlType finalFieldType = fieldType;
      if (createIfMissing) {
        Runnable loadOrCreate = () -> {
          dupVal();    // Save parent in case field is null and we need to store a value
          emitIf(asyncAutoCreateAllowed(), IfTest.IS_NULL,
                 () -> {
                   if (isStatic) {
                     popVal();
                   }
                   loadClassField(parentClass.getInternalName(), fieldName, finalFieldType, isStatic);
                   dupVal();
                 },
                 () -> {
                   popVal();             // pop the duplicate null
                   // If field is ANY then create Map/List as appropriate. Otherwise create value of right type.
                   loadDefaultValueOrNewInstance(finalFieldType.is(ANY) ? expr.type : finalFieldType, expr.location);
                   setStackType(finalFieldType);
                   expect(2);
                   dupValX1();          // Copy value and move it two slots
                   storeClassField(parentClass.getInternalName(), fieldName, finalFieldType, false);
                 },
                 () -> {
                   // Not null so for x.y we have on stack: ..., x, y
                   // We need to get rid of x so swap and pop to get: ..., y
                   swap();
                   popVal();
                 });
        };
        if (node.operator.is(QUESTION_DOT, QUESTION_SQUARE) && couldBeNull(node.left)) {
          emitIf(false, IfTest.IS_NOTNULL,
                 () -> dupVal(),
                 loadOrCreate,
                 () -> checkCast(finalFieldType.boxed()));
        }
        else {
          loadOrCreate.run();
        }
      }
      else {
        // If using ?. then only load field if parent not null
        if (node.operator.is(QUESTION_DOT, QUESTION_SQUARE)) {
          emitIf(false, IfTest.IS_NOTNULL,
                 () -> dupVal(),
                 () -> {
                   if (isStatic) {
                     popVal();
                   }
                   loadClassField(parentClass.getInternalName(), fieldName, finalFieldType, isStatic);
                   box();
                 },
                 () -> checkCast(finalFieldType.boxed()));
        }
        else {
          if (isStatic) {
            popVal();
          }
          loadClassField(parentClass.getInternalName(), fieldName, fieldType, isStatic);
        }
      }
      lastNode = node;
    }
  }

  /**
   * Validate number and type of arguments if possible.
   * <p>If we have single arg of type List/ANY then we need to distinguish between the situation where the List
   * is supposed to be a list of args or the List is just the value for the first parameter.
   * If the function has more than one mandatory argument or the type of the first parameter is not compatible
   * with the arg being a list then we assume that the List/ANY must be a list of arg values and we then defer
   * any further validation until runtime (since we usually don't know what is inside the list at compile time).</p>
   * <p>We also allow List/ANY to be passed to a function taking no args and then validate at runtime that the
   * List is empty.</p>
   * <p>If the single argument is a Map then we might have named args or we might just have a Map.
   * For normal functions/methods we only support named args which are flagged as named args (by the Parser at
   * compile time). For constructors (init method) we allow arbitrary Maps to be used to populate the fields of
   * the object.</p>
   * <p>For normal methods/functions, if we have named args, we convert them to an ordered list of
   * args. This allows us to use standard method/function invocation (as long as any additional
   * optional args are simple constants - otherwise we fallback to invoking wrapper).</p>
   * @return Pair of (true if args validated and false if validation should be deferred to runtime) and
   *         (original args or named args converted to ordered arg list)
   */
  Pair<Boolean,List<Expr>> validateArgs(List<Expr> args, FunctionDescriptor func, Token location, boolean isInitMethod, JactlType initClass) {
    int       argCount = args.size();
    JactlType arg0Type = argCount > 0 ? args.get(0).type : null;
    if (!isInitMethod && argCount == 1 && arg0Type.is(ANY, LIST)) {
      if (func.paramCount != 1 && func.mandatoryArgCount != 1) {
        if (func.mandatoryArgCount > 1 ||
            func.paramCount == 0 ||
            arg0Type.is(ANY) ||
            !func.paramTypes.get(0).is(LIST)) {
          // Runtime validation if more than one mandatory arg or first arg is compatible with List/ANY
          return Pair.of(false,args);
        }
      }
    }
    boolean         namedArgs  = Utils.isNamedArgs(args);
    List<JactlType> paramTypes = func.paramTypes;
    List<String>    paramNames = func.paramNames;
    if (namedArgs && paramNames == null) {
      throw new CompileError(func.name + " does not support invocation with named arguments", location);
    }

    if (namedArgs) {
      return Pair.of(true, validateNamedArgs(args, func, location, isInitMethod, initClass));
    }
    else {
      List<String> missingArgs = new ArrayList<>();
      if (!func.isVarArgs && argCount > func.paramCount) {
        if (isInitMethod) {
          throw new CompileError("Too many arguments for constructor (passed " + argCount + " but there " + (func.paramCount==1?"is ":"are ") + (func.paramCount == 0 ? "no": "only " + func.paramCount) + " mandatory "
                                 + Utils.plural("field",func.paramCount) + ")", location);
        }
        throw new CompileError("Too many arguments (passed " + argCount + " but expected only " + func.paramCount + ")", location);
      }

      if (argCount < func.mandatoryArgCount) {
        if (func.paramNames == null) {
          if (isInitMethod) {
            throw new CompileError("Missing mandatory arguments for constructor (there are " + func.mandatoryArgCount + "mandatory fields but only passed " + argCount + ")", location);
          }
          throw new CompileError("Missing mandatory arguments (expected " + func.mandatoryArgCount + " but only passed " + argCount + ")", location);
        }
        missingArgs = func.paramNames.subList(argCount, func.mandatoryArgCount);
      }
      else {
        // Validate arguments are of the right type
        for (int i = 0; i < argCount; i++) {
          JactlType paramType = paramTypes.get(i);
          Expr       argExpr   = args.get(i);
          JactlType argType   = argExpr.type;
          // Check for varArgs (we already know it must be last param)
          if (paramType.is(OBJECT_ARR)) {
            break;
          }
          validateArg(argExpr, paramType, argExpr.location);
        }
      }
      if (missingArgs.size() > 0) {
        throw new CompileError("Missing mandatory " + Utils.plural(isInitMethod ? "field" : "argument", missingArgs.size()) + ": " + String.join(", ", missingArgs), location);
      }
    }
    return Pair.of(true,args);
  }

  /**
   * Validate named arguments and turn them back into an order list of args based on parameter order.
   * We fill in any missing values with default values unless default value is non-trivial.
   * If multiple argument values potentially have side-effects and argument order differs from parameter
   * order then return original args to force use of wrapper since evaluation order should be based on 
   * argument order at call site not parameter order.
   * We know argument order is safe if at most one value is non-const (so at most one side-effect).
   * @param args          singleton list of Expr.MapLiteral representing the named args
   * @param func          the function/method
   * @param location      location for errors
   * @param isInitMethod  true if this is for a "new" invocation
   * @param initClass     the JactlType for the class (if doing "new")
   * @return the ordered args (or original args if isInitMethod is true or arg values are non-const or we found an error)
   */
  private List<Expr> validateNamedArgs(List<Expr> args, FunctionDescriptor func, Token location, boolean isInitMethod, JactlType initClass) {
    List<String> missingArgs = new ArrayList<>();

    // For init methods the parameter names and types come from the ClassDescriptor because the init method only
    // has the mandatory parameters while the wrapper (the one taking named arg values) accepts values for all fields.
    List<String>    paramNames = isInitMethod ? initClass.getClassDescriptor().getAllFieldNames() : func.paramNames;
    List<JactlType> paramTypes = isInitMethod ? initClass.getClassDescriptor().getAllFieldTypes() : func.paramTypes;

    Function<Expr,String>  argNameGet  = expr -> ((Expr.Literal)expr).value.getStringValue();
    List<Pair<Expr, Expr>> mapEntries  = ((Expr.MapLiteral) args.get(0)).entries;
    Map<String, Expr>      namedArgMap = new HashMap<>();
    List<String>           argNames    = new ArrayList<>();
    for (Pair<Expr, Expr> pair : mapEntries) {
      String name = argNameGet.apply(pair.first);
      namedArgMap.put(name, pair.second);
      argNames.add(name);
    }

    // Make sure there are no missing arguments and check argument types are compatible
    // with parameter types. Remove each named arg as we validate.
    // Build up list of args in correct order.
    List<Expr> orderedArgs = isInitMethod ? null : new ArrayList<>();
    boolean seenNonConstOutOfOrder = false;
    boolean outOfOrder = false;
    int argIdx = 0;
    for (int i = 0; i < paramNames.size(); i++) {
      String     paramName = paramNames.get(i);
      JactlType paramType = paramTypes.get(i);
      Expr      argExpr   = namedArgMap.get(paramName);
      if (argExpr == null) {
        if (func.mandatoryParams.contains(paramName)) {
          missingArgs.add(paramName);
        }
        else if (orderedArgs != null && func.defaultVals[i] != NON_TRIVIAL) {
          // If default value is a trivial const we can insert it
          Expr.Literal literal = createLiteral(location, func.defaultVals[i]);
          if (literal == null) {
            orderedArgs = null;
          }
          else {
            orderedArgs.add(literal);
          }
        }
        else {
          // Can't use default value so must use wrapper
          orderedArgs = null;
        }
      }
      else {
        // We have a value for this parameter
        String argName = argNames.get(argIdx++);
        if (!paramName.equals(argName)) {
          outOfOrder = true;
        }
        validateArg(argExpr, paramType, namedArgMap.get(paramName).location);
        if (!isInitMethod && orderedArgs != null) {
          if (func.isVarArgs && i == paramNames.size() - 1) {
            // For varargs, the last list arg turns into multiple positional args
            if (argExpr instanceof Expr.ListLiteral && argExpr.isConst) {
              orderedArgs.addAll(((Expr.ListLiteral) argExpr).exprs);
            }
            else {
              orderedArgs = null;    // Will need to use wrapper
            }
          }
          else {
            if (argExpr.isConst || !seenNonConstOutOfOrder) {
              orderedArgs.add(argExpr);
            }
            if (!argExpr.isConst && outOfOrder) {
              if (seenNonConstOutOfOrder) {
                // Too many non-const arg values so fallback to wrapper
                orderedArgs = null;
              }
              seenNonConstOutOfOrder = true;
            }
          }
        }
        namedArgMap.remove(paramName);
      }
    }

    boolean hasError = !namedArgMap.isEmpty() || !missingArgs.isEmpty();
    
    // If there are any named args left then they are unknown ones
    if (namedArgMap.size() > 0) {
      // Use location of first extraneous argument for error
      List<Expr> keys = mapEntries.stream()
                                  .filter(entry -> namedArgMap.containsKey(argNameGet.apply(entry.first)))
                                  .map(entry -> entry.first)
                                  .collect(Collectors.toList());
      error("No such " + Utils.plural(isInitMethod ? "field" : "parameter", namedArgMap.size()) + ": "
                             + keys.stream().map(expr -> argNameGet.apply(expr)).collect(Collectors.joining(", ")) +
                             (isInitMethod ? " in object of type " + initClass : ""),
                             keys.get(0).location);
    }
    if (missingArgs.size() > 0) {
      error("Missing mandatory " + Utils.plural(isInitMethod ? "field" : "argument", missingArgs.size()) + ": " + String.join(", ", missingArgs), location);
    }
    
    // If there are no errors, we can convert the named args back into a positioned args
    // for more efficient method invocation
    return hasError || isInitMethod || orderedArgs == null ? args : orderedArgs;
  }

  private static Expr.Literal createLiteral(Token location, Object value) {
    Token token = null;
    JactlType type = null;
    if (value == null) {
      token = new Token(TokenType.NULL, location);
      type = ANY;
    }
    else if (value instanceof String) {
      token = location.newLiteral((String) value);
      type = STRING;
    }
    else if (value instanceof Integer) {
      token = new Token(INTEGER_CONST, location).setValue(value);
      type = INT;
    }
    else if (value instanceof Long) {
      token = new Token(LONG_CONST, location).setValue(value);
      type = LONG;
    }
    else if (value instanceof Double) {
      token = new Token(DOUBLE_CONST, location).setValue(value);
      type = DOUBLE;
    }
    else if (value instanceof BigDecimal) {
      token = new Token(DECIMAL_CONST, location).setValue(value);
      type = DECIMAL;
    }
    else if (value instanceof Byte) {
      token = new Token(BYTE_CONST, location).setValue(value);
      type = BYTE;
    }
    else {
      return null;
    }
    Expr.Literal expr = new Expr.Literal(token);
    expr.type = type;
    return expr;
  }
  
  private void validateArg(Expr argExpr, JactlType paramType, Token location) {
    if (argExpr.type.is(MAP) && paramType.isJactlClass()) {
      FunctionDescriptor initMethod = paramType.getJactlClassDescriptor().getInitMethod();
      if (argExpr.isConstMap()) {
        validateNamedArgs(Utils.listOf(argExpr), initMethod, argExpr.location, true, paramType);
      }
    }
    else
    if (!argExpr.type.isCastableTo(paramType)) {
      paramType = paramType.is(OBJECT_ARR) ? LIST : paramType;
      if (paramType.is(FUNCTION) && argExpr instanceof Expr.Call && ((Expr.Call) argExpr).args.isEmpty() && ((Expr.Call)argExpr).callee instanceof Expr.Identifier) {
        String function = ((Expr.Identifier) ((Expr.Call) argExpr).callee).identifier.getStringValue();
        error("Expected function but was passed '" + function + "()' of type " + argExpr.type + ": did you mean '" + function + "' on its own?", argExpr.location);
      }
      else {
        error("Cannot cast argument of type " + argExpr.type + " to parameter type of " + paramType, location);
      }
    }
  }

  private static JactlType getFieldType(JactlType type, String fieldName) {
    JactlType fieldType = type.getClassDescriptor().getField(fieldName);
    if (fieldType == null) {
      fieldType = type.getClassDescriptor().getStaticField(fieldName);
    }
    assert fieldType != null : "couldn't find field '" + fieldName + "' in class " + type;
    return fieldType;
  }

  /**
   * Emit code for an if where there is a condition that emits a boolean expression and then
   * runnables for emitting the statements for the true and false branches.
   * We take care of manipulating the type stack and check that the stacks for the true and
   * false branches match at the end.
   */
  enum IfTest {
    // NOTE: opCode is op code for false test
    IS_TRUE(IFEQ),
    IS_NOTTRUE(IFNE),
    IS_NULL(IFNONNULL),
    IS_NOTNULL(IFNULL);
    final int opCode; IfTest(int opCode) { this.opCode = opCode; }
  }

  /**
   * Emit an if with a test, a true set of statements, and a false set of statements.
   * NOTE: the usesTryCatch should be set to true if either of the true/false statements
   * includes a try/catch where the catch does not immediately rethrow - i.e. a catch that
   * falls through to subsequent code.
   * @param usesTryCatch     true if we wrap code that has try/catch where catch falls through
   * @param testInstruction  the type of test for the if condition (see {@link IfTest})
   * @param condition        the code to execute to get and expression value on the stack for the test
   * @param trueStmts        the code to execute if the test is true
   * @param falseStmts       the code to execute if the test is false
   */
  void emitIf(boolean usesTryCatch, IfTest testInstruction, Runnable condition, Runnable trueStmts, Runnable falseStmts) {
    emitIf(usesTryCatch, true, testInstruction, condition, trueStmts, falseStmts);
  }
  
  void emitIf(boolean usesTryCatch, boolean verifyStacks, IfTest testInstruction, Runnable condition, Runnable trueStmts, Runnable falseStmts) {
    trueStmts  = trueStmts == null ? () -> {} : trueStmts;
    falseStmts = falseStmts == null ? () -> {} : falseStmts;
    
    condition.run();

    // If async or code that uses try/catch then any stack values will be stored into locals
    // and so if we have stmts for both branches then we need to save stack in locals to ensure
    // that result after each branch from a stack point of view looks the same or is at least close
    // enough that simple saving or loading values makes the stack the same.
    if (usesTryCatch) {
      stack.convertStackToLocals();
    }

    Label ifFalse = new Label();
    expect(1);
    mv.visitJumpInsn(testInstruction.opCode, ifFalse);
    popType();

    // Save stack and locals
    LocalTypes savedState = stack.copy();

    trueStmts.run();
    Label end = new Label();
    mv.visitJumpInsn(GOTO, end);
    
    mv.visitLabel(ifFalse);               // :ifFalse
    
    // Restore stack to how it was before trueStmts ran
    LocalTypes trueState = stack;
    stack = savedState;
    falseStmts.run();
    if (verifyStacks) {
      // Make sure that both branches leave stack the same
      assert stack.stackTypesEqual(trueState) : "Stack for true/false branches differ:\n true=" + trueState + "\n false=" + stack;
      // If there are differences about which stack elements are really on the stack and which ones are in locals
      // then make the false branch match the true branch
      assert stack.stacksEqual(trueState) || stack.stacksAreMostlyEqual(1, trueState) && (trueState.peek().isStack() || stack.peek().isStack()) :
              "Stack for true/false branches differ by more than one entry:\n true=" + trueState + "\n false=" + stack;
      stack.makeSameAs(trueState, 1);
      assert stack.localsEqual(trueState) : "locals differ between true and false branches:\n true  = " + trueState + "\n false = " + stack;
    }
    mv.visitLabel(end);                   // :end
  }

  private void allocateHeapLocal(Expr.VarDecl varDecl) {
    _newInstance(HeapLocal.class);
    mv.visitLabel(varDecl.declLabel = new Label());
    _storeLocal(varDecl.slot);
  }

  private void newInstance(JactlType type) {
    newInstance(type, 0, null, null, null);
  }

  private void newInstance(JactlType type, int numDimensionsSepcified, Expr.MethodCall callInit, List<Expr> args, Token location) {
    if (type.is(ARRAY)) {
      expect(numDimensionsSepcified);
      Utils.newArray(mv, type, numDimensionsSepcified, location);
      popType(numDimensionsSepcified); // pop the array size(s)
      pushType(type);
    }
    else {
      if (type.isHostClass()) {
        // For host class instances we have to call the actual constructor with any args
        Class<?> javaClass = type.getJavaClass();
        Constructor constructor = (Constructor)classCompiler.context.findMatchingHostClassConstructor(javaClass, JactlContext.getJactlTypes(args), err -> { throw new CompileError(err, location); });

        if (constructor == null) {
          loadConst(javaClass);
          loadLocation(location);
          loadArgsAsObjectArr(args);
          invokeMethod(RuntimeUtils.INVOKE_HOST_CONSTRUCTOR);
          checkCast(type);
        }
        else {
          // If we have any async args we need to evaluate them first because we can't save the state
          // of an uninitialised instance. Normally we would just rely on invokeMaybeAsync() to take
          // care of preserving the stack and any locals but a freshly "newed" instance (before call to
          // to "<init>" can't be saved. It must be initialised first.
          boolean asyncArgs = false;
          for (Expr arg : args) {
            if (arg.isAsync) {
              asyncArgs = true;
            }
          }
          if (asyncArgs) {
            compileAndConvert(args, constructor.getParameterTypes(), constructor.isVarArgs());
            // Save args (in reverse order since they are on a stack)
            List<Integer> argSlots = IntStream.range(0, args.size()).map(i -> stack.saveInTemp()).boxed().collect(Collectors.toList());
            _newInstance(type.getInternalName(), type.isHostClass());
            pushType(type);
            dupVal();
            // Restore args using argSlots in reverse order
            for (int i = argSlots.size() - 1; i >= 0; i--) {
              loadLocal(argSlots.get(i));
            }
            invokeAndCatchHostClassMethod(javaClass, constructor, VOID, location);
          }
          else {
            _newInstance(type.getInternalName(), type.isHostClass());
            pushType(type);
            dupVal();
            compileAndConvert(args, constructor.getParameterTypes(), constructor.isVarArgs());
            invokeAndCatchHostClassMethod(javaClass, constructor, VOID, location);
          }
        }
      }
      else if (type.is(INSTANCE)) {
        _newInstance(type.getInternalName(), type.isHostClass());
        pushType(type);
        compile(callInit);
      }
    }
  }
  
  private void compileAndConvert(List<Expr> args, Class<?>[] types, boolean isVarArgs) {
    boolean storeInVarArgs = false;  // current arg needs to be stored in var args array
    JactlType arrType = null;
    int varArgsArrSlot = -1;
    if (isVarArgs && args.size() == types.length) {
      // Check if last arg is already an array of appropriate type or not
      JactlType lastArgType = args.get(args.size() - 1).type;
      JactlType varArgsType = classCompiler.context.typeFromClass(types[types.length - 1]);
      if (lastArgType.is(ARRAY) && lastArgType.getArrayElemType().isConvertibleTo(varArgsType.getArrayElemType(), true)) {
        isVarArgs = false;   // No special processing needed
      }
    }
      
    if (isVarArgs) {
      // Create our array object and add args to array
      arrType = getTypeFromClass(types[types.length - 1]);
      _loadConst(args.size() - types.length + 1);      // size of varArgs array
      Utils.newArray(mv, arrType, 1);
      pushType(arrType);
      varArgsArrSlot = stack.allocateSlot(arrType);
      storeLocal(varArgsArrSlot);
    }
    int arrIdx = 0;
    JactlType paramType = null;
    for (int i = 0; i < args.size(); i++) {
      if (!isVarArgs || i < types.length - 1) {
        paramType = getTypeFromClass(types[i]);
      }
      else if (isVarArgs && i == types.length - 1) {
        storeInVarArgs = true;
        paramType = arrType.getArrayElemType();
      }
      JactlType jactlType = paramType;
      switch (paramType.getType()) {
        case CHAR:  jactlType = STRING; break;
        case SHORT: jactlType = INT;    break;
        case FLOAT: jactlType = DOUBLE; break;
      }
      if (paramType.isBoxed() && !jactlType.isBoxed()) {
        jactlType = jactlType.boxed();
      }
      desiredType = jactlType;
      Expr arg = args.get(i);
      compile(arg);
      convertTo(jactlType, arg, true, arg.location);
      if (paramType != jactlType) {
        if (paramType.isBoxed()) {
          JactlType finalParamType = paramType;
          emitIf(false, IfTest.IS_NULL,
                 () -> dupVal(),
                 () -> checkCast(finalParamType),   // pass null through for boxed types
                 () -> {
                   unboxAlways();
                   convertToCharShortFloat(finalParamType, arg);
                   box();
                 });
        }
        else {
          convertToCharShortFloat(paramType, arg);
        }
      }
      if (storeInVarArgs) {
        loadLocal(varArgsArrSlot);
        swap();
        loadConst(arrIdx++);
        swap();
        Utils.storeArrayElement(mv, paramType);
        popType(3);
      }
    }
    if (isVarArgs) {
      loadLocal(varArgsArrSlot);
    }
    stack.freeSlot(varArgsArrSlot);
  }

  private void convertToCharShortFloat(JactlType argType, Expr arg) {
    switch (argType.getType()) {
      case CHAR:
        loadLocation(arg.location);
        invokeMethod(RuntimeUtils.STRING_TO_CHAR);
        break;
      case SHORT:
        mv.visitInsn(I2S);
        setStackType(SHORT);
        break;
      case FLOAT:
        mv.visitInsn(D2F);
        setStackType(FLOAT);
        break;
    }
  }

  private void convertFromCharShortFloat() {
    JactlType type = peek().unboxed();
    switch (type.getType()) {
      case CHAR:
        unboxIfNeeded();
        invokeMethod(RuntimeUtils.CHAR_TO_STRING);
        break;
      case SHORT:
        // Nothing to do
        unboxIfNeeded();
        setStackType(INT);
        break;
      case FLOAT:
        unboxIfNeeded();
        mv.visitInsn(F2D);
        setStackType(DOUBLE);
        break;
      default:
        if (type.couldBeJactlType()) {
          unboxIfNeeded();
          invokeMethod(RuntimeUtils.CONVERT_TO_JACTL_TYPE);
        }
        break;
    }
  }

  private void _newInstance(Class clss) {
    _newInstance(clss, false);
  }
  
  private void _newInstance(Class clss, boolean isHostClass) {
    _newInstance(Type.getInternalName(clss), isHostClass);
  }

  private void _newInstance(String className) {
    _newInstance(className, false);
  }
  
  private void _newInstance(String className, boolean isHostClass) {
    mv.visitTypeInsn(NEW, className);
    if (!isHostClass) {
      mv.visitInsn(DUP);
      // Invoke <init> if not a host class. For host classes we invoke <init> in visitMethodCall.
      mv.visitMethodInsn(INVOKESPECIAL, className, "<init>", "()V", false);
    }
  }

  private void promoteToHeapLocal(Stmt.VarDecl param) {
    Expr.VarDecl varDecl = param.declExpr;
    // Load value from old slot
    loadLocal(varDecl.slot);

    // Allocate new slot for the HeapLocal
    varDecl.slot = stack.allocateSlot(HEAPLOCAL);
    allocateHeapLocal(varDecl);

    // Store value into new HeapLocal
    storeVar(varDecl);
  }

  /**
   * Load methodHandle onto stack after it has been bound to any heap local params it needs.
   */
  private void loadBoundMethodHandle(Expr.FunDecl funDecl) {
    // The method handle will point to the wrapper function
    Expr.FunDecl wrapperFunDecl = funDecl.wrapper;

    // Load the handle
    boolean isClosure = funDecl.isClosure();
    boolean isStatic  = funDecl.isStatic();
    if (isClosure) {
      if (isStatic) {
        loadClassField(classCompiler.internalName,
                       Utils.staticHandleName(wrapperFunDecl.functionDescriptor.implementingMethod),
                       FUNCTION, true);
      }
      else {
        loadLocal(0);  // "this"
        loadClassField(classCompiler.internalName,
                       Utils.handleName(wrapperFunDecl.functionDescriptor.implementingMethod),
                       FUNCTION,false);
      }
    }
    else {
      // Value of the variable will be the handle for the function
      loadClassField(classCompiler.internalName,
                     Utils.staticHandleName(wrapperFunDecl.functionDescriptor.implementingMethod),
                     FUNCTION,true);

      // For non-static methods we need to bind them to "this" (for closures the constructor has already done this)
      if (!isStatic) {
        loadLocal(0);
        invokeMethod(JactlMethodHandle.BIND_TO_METHOD);
      }
    }

    // If there are implicit closed over heap var params then bind them so we don't need to pass
    // them every time
    boolean badVar = false;
    for (Map.Entry<Expr.VarDecl,Expr.VarDecl> entry: wrapperFunDecl.heapLocals.entrySet()) {
      Expr.VarDecl p = entry.getValue();
      if (p.parentVarDecl.slot == -1) {
        badVar = true;
      }
      else {
        // Load HeapLocal  (not the value contained in it) from _our_ copy of this
        // var (p.varDecl.slot not p.slot)
        loadLocal(p.parentVarDecl.slot);
        invokeMethod(JactlMethodHandle.BIND_TO_METHOD);
      }
    }

    // If we have forward references to variables that have not yet been initialised
    if (badVar) {
      List<String> badVars = wrapperFunDecl.heapLocals.values()
                                                      .stream()
                                                      .filter(p -> p.parentVarDecl.slot == -1)
                                                      .map(p -> p.name.getStringValue())
                                                      .collect(Collectors.toList());
      if (badVars.size() > 0) {
        boolean plural = badVars.size() > 1;
        error("Function " + funDecl.nameToken.getStringValue() + " closes over variable" +
              (plural ? "s " : " ") + String.join(",", badVars.toArray(new String[badVars.size()])) +
              " that " + (plural ? "have" : "has") + " not yet been initialised", funDecl.location);
      }
    }
  }

  private void emitReturn(JactlType returnType) {
    expect(1);
    Utils.emitReturn(mv, returnType);
  }

  public static String getMethodDescriptor(Expr.FunDecl funDecl) {
    return getMethodDescriptor(funDecl.returnType, methodParamTypes(funDecl));
  }

  public static String getMethodDescriptor(FunctionDescriptor func) {
    return func.getMethodDescriptor();
  }

  private static String getMethodDescriptor(JactlType returnType, List<JactlType> paramTypes) {
    // Method descriptor is return type followed by array of parameter types.
    Type[] pTypes = new Type[paramTypes.size()];
    for (int i = 0; i < pTypes.length; i++) {
      pTypes[i] = paramTypes.get(i).descriptorType();
    }
    return Type.getMethodDescriptor(returnType.descriptorType(), pTypes);
  }

  public static MethodType getMethodType(Class<?> returnType, List<JactlType> paramTypes) {
    Class[] paramClasses = new Class[paramTypes.size()];
    for (int i = 0; i < paramTypes.size(); i++) {
      JactlType type = paramTypes.get(i);
      // Map byte to short to avoid issues with Jactl using unsigned bytes
      paramClasses[i] = type.is(BYTE) ? short.class : type.classFromType();
    }
    return MethodType.methodType(returnType, paramClasses);
  }

  public static MethodType getTypeForMethodCall(boolean isStatic, Class<?> returnType, List<Expr> exprs) {
    Class[] paramClasses = new Class[exprs.size() + (isStatic ? 0 : 1)];
    int idx = 0;
    if (!isStatic) {
      paramClasses[idx++] = Object.class;        // the target object
    }
    for (int i = 0; i < exprs.size(); i++) {
      JactlType type = exprs.get(i).type;
      // Map byte to short to avoid issues with Jactl using unsigned bytes
      paramClasses[idx++] = type.is(BYTE) ? short.class : type.classFromType();
    }
    return MethodType.methodType(returnType, paramClasses);
  }

  private static List<JactlType> methodParamTypes(Expr.FunDecl funDecl) {
    // We include a HeapLocal object for each heap var param that the function needs
    // before adding a type for each actual parameter.
    List<JactlType> params = new ArrayList<>();
    for (int i = 0; i < funDecl.heapLocals.size(); i++) {
      params.add(HEAPLOCAL);
    }
    // Add Continuation after HeapLocals for async functions and for wrappers
    FunctionDescriptor descriptor = funDecl.functionDescriptor;
    if (descriptor.isAsync() || funDecl.isWrapper) {
      params.add(CONTINUATION);
    }
    if (descriptor.needsLocation) {
      params.add(STRING);
      params.add(INT);
    }
    for (Stmt.VarDecl p : funDecl.parameters) {
      params.add(p.declExpr.isPassedAsHeapLocal ? HEAPLOCAL : p.declExpr.type);
    }
    return params;
  }

  ///////////////////////////////////////////////

  // = Type stack

  private void pushType(Class clss) {
    stack.push(getTypeFromClass(clss));
  }

  private JactlType getTypeFromClass(Class clss) {
    return classCompiler.context.typeFromClass(clss);
  }

  void pushType(JactlType type) {
    stack.push(type);
  }

  /**
   * Return type of top element on stack
   */
  JactlType peek() {
    return stack.peek().type;
  }

  /**
   * Return type of second element on stack
   */
  private JactlType peek2() {
    return stack.peekType2();
  }

  /**
   * Set type of top element on stack
   */
  private void setStackType(JactlType type) {
    stack.setStackType(type);
  }

  JactlType popType() {
    return stack.pop();
  }

  void popType(int count) {
    stack.pop(count);
  }

  /**
   * Expect n entries on the real stack. Converts any entries that are locals back into stack values.
   */
  void expect(int n) {
    stack.expect(n);
  }

  private void dupType() {
    stack.dup();
  }

  /**
   * Swap types on type stack and also swap values on JVM stack
   */
  void swap() {
    stack.swap();
  }
  
  void swap(boolean doSwap) {
    if (doSwap) {
      swap();
    }
  }

  /**
   * Duplicate whatever is on the JVM stack and duplicate type on type stack.
   * For double and long we need to duplicate top two stack elements
   */
  void dupVal() {
    stack.dupVal();
  }

  /**
   * Duplicate top most element and move it
   * <pre>
   * Before:  ..., y, x
   * After:   ..., x, y, x
   * </pre>
   */
  private void dupValX1() {
    stack.dupValX1();
  }

  /**
   * Duplicate value on JVM stack but don't touch type stack
   */
  void _dupVal() {
    stack._dupVal();
  }

  /**
   * Duplicate top two elemenets on the stack:
   * <pre>
   *   ... x, y ->
   *   ... x, y, x, y
   * </pre>
   * Note that we need to take care whether any of the types are long or double
   * since the JVM operation dup2 only duplicates the top two slots of the stack
   * rather than the top two values.
   */
  private void dupVal2() {
    stack.dupVal2();
  }

  /**
   * Pop value off JVM stack and corresponding type off type stack
   */
  void popVal() {
    stack.popVal();
  }

  void popVal(int n) {
    stack.popVal(n);
  }
  
  void popVal(boolean doPop) {
    if (doPop) {
      popVal();
    }
  }

  /**
   * Pop value off JVM stack but don't touch type stack
   */
  void _popVal() {
    stack._popVal();
  }

  private void _popVal(int n) {
    stack._popVal(n);
  }

  /**
   * Box value on the stack based on the type
   */
  void box() {
    JactlType type = peek();
    if (type.isPrimitive()) {
      expect(1);
      Utils.box(mv, type);
      popType();
      pushType(type.boxed());
    }
  }

  /**
   * Unbox value on the stack based on the type
   */
  void unbox(Expr expr) {
    JactlType type = peek();
    if (type.isPrimitive()) {
      // Nothing to do if not boxed
      return;
    }
    if (type.unboxed().isPrimitive() && expr.couldBeNull) {
      throwIfNull("Null value found where " + type.unboxed() + " needed", expr.location);
    }
    unboxAlways();
  }

  void unboxIfNeeded() {
    JactlType type = peek();
    if (type.isPrimitive()) {
      // Nothing to do if not boxed
      return;
    }
    unboxAlways();
  }

  void unboxAlways() {
    expect(1);
    switch (peek().getType()) {
      case BOOLEAN:
        invokeMethod(BOOLEAN_VALUE_METHOD);
        break;
      case BYTE:
        invokeMethod(BYTE_VALUE_METHOD);
        _loadConst(255);
        mv.visitInsn(IAND);
        break;
      case CHAR:
        invokeMethod(CHAR_VALUE_METHOD);
        break;
      case SHORT:
        invokeMethod(SHORT_VALUE_METHOD);
        break;
      case INT:
        invokeMethod(INT_VALUE_METHOD);
        break;
      case LONG:
        invokeMethod(LONG_VALUE_METHOD);
        break;
      case FLOAT:
        invokeMethod(FLOAT_VALUE_METHOD);
        break;
      case DOUBLE:
        invokeMethod(DOUBLE_VALUE_METHOD);
        break;
      default:
        // For other types (expr.g. DECIMAL) don't do anything if asked to unbox
        return;
    }
    setStackType(peek().unboxed());
  }

  ///////////////////////////////////////////////////////////////

  /**
   * Load null onto stack
   * @param type  the type to put onto type stack for the null
   */
  private void loadNull(JactlType type) {
    _loadConst(null);
    pushType(type.boxed());
  }

  void loadNullContinuation() {
    _loadConst(null);
    pushType(CONTINUATION);
  }

  /**
   * Load constant value onto JVM stack and also push type onto type stack.
   * Supports Boolean, numeric types, BigDecimal, String, and null.
   * @param obj  object to load on stack
   */
  Void loadConst(Object obj) {
    if (obj != null && (obj instanceof List || obj instanceof Map || obj.getClass().isArray())) {
      loadClassConstant(obj);
    }
    else {
      pushType(_loadConst(obj));
    }
    return null;
  }

  /**
   * Load object onto JVM stack but don't alter type stack
   */
  JactlType _loadConst(Object obj) {
    return Utils.loadConst(mv, obj, classCompiler.context);
  }

  void loadDefaultValue(JactlType type) {
    switch (type.getType()) {
      case BOOLEAN:     loadConst(Boolean.FALSE);     break;
      case BYTE:        loadConst((byte)0);           break;
      case INT:         loadConst(0);            break;
      case LONG:        loadConst(0L);           break;
      case DOUBLE:      loadConst( 0D);          break;
      case DECIMAL:     loadConst(BigDecimal.ZERO);   break;
      case STRING:      loadConst("");           break;
      case ANY:         loadConst(null);         break;
      case INSTANCE:    loadConst(null);         break;
      case FUNCTION:    loadConst(null);         break;   // use null for the moment to indicate identity function
      case MATCHER:
        _newInstance(RegexMatcher.class);
        pushType(MATCHER);
        break;
      case MAP:
        _newInstance(Utils.JACTL_MAP_TYPE);
        pushType(MAP);
        break;
      case LIST:
        _newInstance(Utils.JACTL_LIST_TYPE);
        pushType(LIST);
        break;
      case ARRAY:
        loadConst(null);
        break;
      default:       throw new IllegalStateException("Internal error: unexpected type " + type);
    }
  }

  /**
   * Convert given int to actual type required
   * @param type   type needed
   * @param value  int value to turn into type
   * @return the Object for the value
   */
  private Object valueOf(JactlType type, int value) {
    switch (type.getType()) {
      case BYTE:     return (byte)value;
      case INT:      return value;
      case LONG:     return (long)value;
      case DOUBLE:   return (double)value;
      case DECIMAL:  return BigDecimal.valueOf(value);
      default:       throw new IllegalStateException("Internal error: unexpected type " + type);
    }
  }

  ///////////////////////////////////////////////////////////////

  // = Conversions

  private void castToIntOrLong(JactlType type, Location location) {
    if (peek().isBoxedOrUnboxed(BYTE, INT, LONG)) {
      // If we already have a primitive int/long then we can convert using standard mechanism
      convertTo(type, null, false, location);
      return;
    }
    if (peek().is(ANY)) {
      expect(1);
      loadConst(!insideTryCatchNullError());
      loadLocation(location);
      invokeMethod(type.is(INT) ? RuntimeUtils.CAST_TO_INT_VALUE_METHOD : RuntimeUtils.CAST_TO_LONG_VALUE_METHOD);
      return;
    }
    throw new IllegalStateException("Internal error: unexpected type " + peek());
  }

  Void convertTo(JactlType type, Expr expr, boolean couldBeNull, Location location) {
    return convertOrCastTo(type, expr, couldBeNull, false, location);
  }

  Void castTo(JactlType type, Expr expr, boolean couldBeNull, Location location) {
    convertOrCastTo(type, expr, couldBeNull, true, location);
    return null;
  }
  
  Void convertOrCastTo(JactlType type, Expr expr, boolean couldBeNull, boolean castOnly, Location location) {
    JactlType stackType = peek();
    if (type.equals(stackType)) {
      return null;
    }
    if (type.isPrimitive() && !type.is(BOOLEAN) && !stackType.isPrimitive() && couldBeNull && couldBeNull(expr)) {
      if (expr.isNull()) {
        error("Cannot convert null value to " + type, location);
      }
      throwIfNull("Cannot convert null value to " + type, location);
    }
    if (type.isBoxed()) {
      if (stackType.isPrimitive()) {
        convertTo(type.unboxed(), expr, false, location);
        box();
      }
      else {
        // Two boxed types, allow null to convert
        emitIf(false, IfTest.IS_NULL,
               () -> dupVal(),
               () -> { popVal(); loadNull(type); },
               () -> { convertTo(type.unboxed(), expr, false, location); box(); });
      }
      return null;
    }
    switch (type.getType()) {
      case BOOLEAN:    return convertToBoolean();
      case BYTE:       return convertToByte(location);
      case INT:        return convertToInt(location);
      case LONG:       return convertToLong(location);
      case DOUBLE:     return convertToDouble(location);
      case DECIMAL:    return convertToDecimal(location);
      case STRING:     return castToString(location);
      case MAP:        return castToMap(location);
      case LIST:       return castToList(location);
      case ANY:        return convertToAny(location);
      case FUNCTION:   return castToFunction(location);
      case ITERATOR:   return null;  // noop
      case NUMBER:     return castToNumber(location);
      case INSTANCE:   return castToInstance(type, expr, castOnly, location);
      case ARRAY:      return convertToArray(type, castOnly, location);
      default:         throw new IllegalStateException("Internal error: Unknown type " + type);
    }
  }

  private Void castToInstance(JactlType type, Expr expr, boolean castOnly, Location location) {
    expect(1);
    JactlType peek = peek();
    if (peek.is(INSTANCE) && peek.getInternalName().equals(type.getInternalName())) {
      return null;
    }
    if (peek.is(ANY,MAP) && type.isJactlClass()) {
      convertToInstance(type, expr, location, location);
      return null;
    }
    if (!type.isPrimitive()) {
      JactlType boxed = peek.boxed();
      if (type.isHostClass()) {
        if (boxed.is(LIST)) { boxed = ARRAY_LIST; }
        if (boxed.is(MAP))  { boxed = LINKED_HASH_MAP; }
      }
      boolean isCastableTo   = boxed.isCastableTo(type);
      boolean isCastableFrom = type.isCastableTo(boxed);
      if (isCastableTo || isCastableFrom) {
        box();
        if (peek.is(ANY) || !isCastableTo) {
          // Don't know type at compile time so we need to check for class cast errors at runtime
          tryCatch(ClassCastException.class, false,
                   () -> checkCast(type),
                   () -> {
                     loadLocation(expr.location);
                     invokeMethod(RuntimeUtils.CLASS_CAST_EXCEPTION_ERROR);
                     mv.visitInsn(ATHROW);
                   });
        }
        else {
          checkCast(type);
        }
        return null;
      }
    }
    error("Cannot convert from " + peek + " to " + type, location);
    return null;
  }

  /**
   * Convert to boolean but first check if source expression is valid to be converted.
   * We don't allow regex strings to be used in a boolean context to avoid confusion
   * between a regex string and a regex match.
   */
  private void convertToBoolean(boolean negated, Expr expr) {
    if (expr instanceof Expr.RegexMatch && ((Expr.RegexMatch) expr).string == null) {
      error("Regex string used in boolean context - add modifier if regex match required", expr.location);
    }
    convertToBoolean(negated);
  }

  private Void convertToBoolean() {
    return convertToBoolean(false);
  }

  /**
   * Convert to boolean and leave a 1 or 0 based on whether truthiness is satisfied.
   * If negated is true we invert the sense of the conversion so that we leave 0 on
   * the stack for "true" and 1 for "false". This allows us to check for "falsiness"
   * more efficiently.
   * @param negated  if true conversion is negated
   */
  private Void convertToBoolean(boolean negated) {
    if (peek().is(BOOLEAN) && !negated) {
      return null;     // Nothing to do
    }
    
    expect(1);

    // For any type that is an Object
    if (!peek().isPrimitive()) {
      loadConst(negated ? true : false);
      invokeMethod(RuntimeUtils.IS_TRUTH_METHOD);
      return null;
    }

    Consumer<Integer> emitConvertToBoolean = opCode -> {
      Label isZero = new Label();
      Label end    = new Label();
      mv.visitJumpInsn(opCode, isZero);
      _loadConst(negated ? 0 : 1);
      mv.visitJumpInsn(GOTO, end);
      mv.visitLabel(isZero);
      _loadConst(negated ? 1 : 0);
      mv.visitLabel(end);
    };

    switch (peek().getType()) {
      case BOOLEAN:
        if (negated) {
          _booleanNot();
        }
        break;
      case BYTE:
      case INT:
        emitConvertToBoolean.accept(IFEQ);
        break;
      case LONG: {
        _loadConst((long)0);
        mv.visitInsn(LCMP);      // Leave 0 on stack if equal to 0
        emitConvertToBoolean.accept(IFEQ);
        break;
      }
      case DOUBLE: {
        _loadConst((double)0);
        mv.visitInsn(DCMPL);
        emitConvertToBoolean.accept(IFEQ);
        break;
      }
      default:
        throw new IllegalStateException("Internal error: unexpected type " + peek());
    }

    popType();
    pushType(BOOLEAN);
    return null;
  }

  private Void convertToByte(SourceLocation location) {
    if (peek().is(BYTE,BOOLEAN)) {
      setStackType(BYTE);
      return null;
    }

    expect(1);
    if (peek().is(ANY, STRING)) {
      loadConst(!insideTryCatchNullError());
      loadLocation(location);
      invokeMethod(RuntimeUtils.CAST_TO_BYTE_METHOD);
      _loadConst(255);
      mv.visitInsn(IAND);
      popType();
      pushType(BYTE);
    }
    else
    if (peek().isBoxed() || peek().is(DECIMAL)) {
      mv.visitTypeInsn(CHECKCAST, "java/lang/Number");
      invokeMethod(NUMBER_BYTE_VALUE_METHOD);
      _loadConst(255);
      mv.visitInsn(IAND);
    }
    else {
      switch (peek().getType()) {
        case INT:     break;
        case LONG:    mv.visitInsn(L2I);   break;
        case DOUBLE:  mv.visitInsn(D2I);   break;
        default:      error("Cannot convert " + peek() + " to byte", (Token)location);
      }
      _loadConst(255);
      mv.visitInsn(IAND);
    }
    popType();
    pushType(BYTE);
    return null;
  }

  private Void convertToInt(SourceLocation location) {
    JactlType type = peek();
    if (type.isBoxed() && type.unboxed().is(INT)) {
      unboxAlways();
      return null;
    }
    if (type.is(INT,BYTE,BOOLEAN)) {
      if (type.is(BYTE)) {
        _loadConst(255);
        mv.visitInsn(IAND);
      }
      setStackType(INT);
      return null;
    }

    expect(1);
    if (type.is(ANY, STRING)) {
      loadConst(!insideTryCatchNullError());
      loadLocation(location);
      invokeMethod(RuntimeUtils.CAST_TO_INT_METHOD);
    }
    else
    if (type.isBoxed() || peek().is(DECIMAL)) {
      mv.visitTypeInsn(CHECKCAST, "java/lang/Number");
      invokeMethod(NUMBER_INT_VALUE_METHOD);
    }
    else {
      switch (type.getType()) {
        case LONG:    mv.visitInsn(L2I);   break;
        case DOUBLE:  mv.visitInsn(D2I);   break;
        default:      error("Cannot convert " + peek() + " to int", (Token)location);
      }
    }
    popType();
    pushType(INT);
    return null;
  }

  private Void convertToLong(SourceLocation location) {
    if (peek().is(LONG)) {
      return null;
    }
    expect(1);
    if (peek().is(ANY,STRING)) {
      loadConst(!insideTryCatchNullError());
      loadLocation(location);
      invokeMethod(RuntimeUtils.CAST_TO_NUMBER_METHOD);
      invokeMethod(NUMBER_LONG_VALUE_METHOD);
    }
    else if (peek().is(BYTE,BYTE.boxed())) {
      if (peek().is(BYTE.boxed())) {
        mv.visitTypeInsn(CHECKCAST, "java/lang/Byte");
        invokeMethod(NUMBER_BYTE_VALUE_METHOD);
      }
      _loadConst(255);
      mv.visitInsn(IAND);
      mv.visitInsn(I2L);
    }
    else if (peek().isBoxed() || peek().is(DECIMAL)) {
      mv.visitTypeInsn(CHECKCAST, "java/lang/Number");
      invokeMethod(NUMBER_LONG_VALUE_METHOD);
    }
    else {
      switch (peek().getType()) {
        case BOOLEAN:
        case BYTE:
        case INT:     mv.visitInsn(I2L);   break;
        case DOUBLE:  mv.visitInsn(D2L);   break;
        default:      error("Cannot convert " + peek() + " to long", (Token)location);
      }
    }
    popType();
    pushType(LONG);
    return null;
  }

  private Void convertToDouble(SourceLocation location) {
    if (peek().is(DOUBLE)) {
      return null;
    }
    expect(1);
    if (peek().is(ANY)) {
      loadConst(!insideTryCatchNullError());
      loadLocation(location);
      invokeMethod(RuntimeUtils.CAST_TO_DOUBLE_METHOD);
      invokeMethod(NUMBER_DOUBLE_VALUE_METHOD);
    }
    else if (peek().is(BYTE,BYTE.boxed())) {
      if (peek().is(BYTE.boxed())) {
        mv.visitTypeInsn(CHECKCAST, "java/lang/Byte");
        invokeMethod(NUMBER_BYTE_VALUE_METHOD);
      }
      _loadConst(255);
      mv.visitInsn(IAND);
      mv.visitInsn(I2D);
    }
    else if (peek().isBoxed() || peek().is(DECIMAL)) {
      mv.visitTypeInsn(CHECKCAST, "java/lang/Number");
      invokeMethod(NUMBER_DOUBLE_VALUE_METHOD);
    }
    else {
      switch (peek().getType()) {
        case BYTE:
        case INT:     mv.visitInsn(I2D);   break;
        case LONG:    mv.visitInsn(L2D);   break;
        default:      error("Cannot convert " + peek() + " to double", (Token)location);
      }
    }
    popType();
    pushType(DOUBLE);
    return null;
  }

  private Void convertToDecimal(SourceLocation location) {
    if (peek().is(DECIMAL)) {
      return null;
    }
    expect(1);
    if (peek().is(ANY,STRING)) {
      loadLocation(location);
      invokeMethod(RuntimeUtils.CAST_TO_DECIMAL_METHOD);
    }
    else
    switch (peek().getType()) {
      case BYTE:
      case INT:
      case LONG:
        convertToLong(location);
        invokeMethod(BIG_DECIMAL_VALUE_OF_LONG_METHOD);
        break;
      case DOUBLE:
        convertToDouble(location);
        invokeMethod(BIG_DECIMAL_VALUE_OF_DOUBLE_METHOD);
        break;
      case DECIMAL:
        break;
      default:
        error("Cannot convert " + peek() + " to Decimal", (Token)location);
    }
    popType();
    pushType(DECIMAL);
    return null;
  }

  private Void castToMap(SourceLocation location) {
    if (peek().is(MAP)) { return null; }
    if (peek().is(ANY,INSTANCE)) {
      expect(1);
      loadLocation(location);
      invokeMethod(RuntimeUtils.CAST_TO_MAP_METHOD);
      return null;
    }
    error("Cannot convert " + peek() + " to Map", (Token)location);
    return null;
  }

  private Void castToList(SourceLocation location) {
    if (peek().is(LIST)) { return null; }
    if (peek().is(ITERATOR,ANY)) {
      expect(1);
      loadLocation(location);
      invokeMethod(RuntimeUtils.CAST_TO_LIST_METHOD);
      return null;
    }
    error("Cannot convert " + peek() + " to List", (Token)location);
    return null;
  }

  private Void castToNumber(SourceLocation location) {
    if (peek().isNumeric()) {
      box();
      return null;
    }
    if (peek().is(ANY)) {
      expect(1);
      loadConst(true);    // captureStackTrace
      loadLocation(location);
      invokeMethod(RuntimeUtils.CAST_TO_NUMBER_METHOD);
      return null;
    }
    error("Cannot convert " + peek() + " to Number", (Token)location);
    return null;
  }

  private Void castToFunction(SourceLocation location) {
    if (peek().is(FUNCTION)) { return null; }
    if (peek().is(ANY)) {
      expect(1);
      loadConst(!insideTryCatchNullError());
      loadLocation(location);
      invokeMethod(RuntimeUtils.CAST_TO_FUNCTION_METHOD);
      return null;
    }
    error("Cannot convert " + peek() + " to Function", (Token)location);
    return null;
  }

  private Void convertToArray(JactlType type, boolean isCast, Location location) {
    if (peek().is(type)) {
      return null;
    }
    if (peek().is(ANY,LIST,ARRAY) || (peek().is(STRING) && type.getArrayElemType().is(BYTE,CHAR))) {
      expect(1);
      loadConst(type);
      loadConst(isCast);
      loadConst(!insideTryCatchNullError());
      loadLocation(location);
      invokeMethod(RuntimeUtils.CONVERT_TO_ARRAY_METHOD);
      checkCast(type);
      return null;
    }
    error("Cannot cast from " + peek() + " to " + type, location);
    return null;
  }

  private Void convertToAny(SourceLocation location) {
    box();
    setStackType(ANY);
    return null;
  }

  private void _booleanNot() {
    _loadConst(1);
    mv.visitInsn(IXOR);
  }

  private void arithmeticNot(Token location) {
    expect(1);
    switch (peek().getType()) {
      case BYTE:
        _loadConst((int)-1);
        mv.visitInsn(IXOR);
        _loadConst(255);
        mv.visitInsn(IAND);
        break;
      case INT:
        _loadConst((int)-1);
        mv.visitInsn(IXOR);
        break;
      case LONG:
        _loadConst((long)-1);
        mv.visitInsn(LXOR);
        break;
      case ANY:
        loadConst(!insideTryCatchNullError());
        loadLocation(location);
        invokeMethod(RuntimeUtils.ARITHMETIC_NOT_METHOD);
        break;
      default: throw new IllegalStateException("Internal error: Unexpected type " + peek().getType() + " for '~'");
    }
  }

  private void arithmeticNegate(Token location) {
    expect(1);
    switch (peek().getType()) {
      case BYTE:    mv.visitInsn(INEG);  _loadConst(255); mv.visitInsn(IAND); break;
      case INT:     mv.visitInsn(INEG);  break;
      case LONG:    mv.visitInsn(LNEG);  break;
      case DOUBLE:  mv.visitInsn(DNEG);  break;
      case DECIMAL:
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/math/BigDecimal", "negate", "()Ljava/math/BigDecimal;", false);
        break;
      case ANY:
        loadConst(!insideTryCatchNullError());
        loadConst(classCompiler.source);
        loadConst(location.getOffset());
        invokeMethod(RuntimeUtils.NEGATE_NUMBER_METHOD);
        break;
      default:
        throw new IllegalStateException("Internal error: unexpected type " + peek());
    }
  }

  private void incOrDec(boolean isPrefix, boolean isInc, Expr expr, boolean isResultUsed, Token operator) {
    if (expr instanceof Expr.Identifier) {
      incOrDecVar(!isPrefix, isInc, (Expr.Identifier)expr, 1, isResultUsed, operator, expr.type);
    }
    else {
      compile(expr);
      unbox(expr);
      if (!isPrefix) {
        if (isResultUsed) {
          dupVal();
        }
        incOrDecValue(isInc, 1, operator);
        popVal();
      }
      else {
        incOrDecValue(isInc, 1, operator);
        convertTo(expr.type, expr, true, operator);
        if (!isResultUsed) {
          popVal();
        }
      }
    }
  }

  /**
   * Increment or decrement variable by given amount.
   * Used for --,++ and for += and -= operations
   * @param isPostfix         true for postfix -- or ++ and false prefix --/++ and for any +=, -= etc operations
   *                          where we want the result after the operation to be the resulting value
   * @param isInc             whether we are incrementing/adding or decrementing/subtracting
   * @param identifierExpr    the Expr.Identifier for the local variable
   * @param amount            the amount to inc/dec or null if amount is already on the stack
   * @param isResultUsed      whether the result is used after the inc/dec
   * @param operator          operator
   * @param type              the type of the result
   */
  private void incOrDecVar(boolean isPostfix, boolean isInc, Expr.Identifier identifierExpr, Object amount, boolean isResultUsed, Token operator, JactlType type) {
    Expr.VarDecl varDecl = identifierExpr.varDecl;
    // If postfix and we use the value then load value before doing inc/dec so we leave
    // old value on the stack
    if (isPostfix && isResultUsed) {
      loadVar(varDecl);
    }

    // Helper to do the inc/dec based on the type of the value
    Consumer<Runnable> incOrDec = (runnable) -> {
      loadVar(varDecl);
      unbox(identifierExpr);
      convertTo(type.unboxed(), null, identifierExpr.couldBeNull, operator);

      // If amount is null then value is already on the stack so swap otherwise
      // load the inc/dec amount
      if (amount == null) {
        swap();
        convertTo(varDecl.type.unboxed(), null, true, operator);
      }
      else {
        loadConst(Utils.convertNumberTo(type, amount));
      }

      runnable.run();
      if (isResultUsed && !isPostfix) {
        dupVal();
      }
      convertTo(varDecl.type.unboxed(), null, false, operator);
      storeVar(varDecl);
    };

    switch (type.getType()) {
      case BYTE:
      case INT:
        if (varDecl.type.isBoxed() || varDecl.isGlobal ||  varDecl.isHeapLocal || varDecl.isField || amount == null) {
          incOrDec.accept(() -> {
            mv.visitInsn(isInc ? IADD : ISUB);
            popType();
            if (varDecl.type.is(BYTE)) { _loadConst(255); mv.visitInsn(IAND); }
          });
        }
        else {
          int intAmt = (int)Utils.convertNumberTo(INT, amount);
          mv.visitIincInsn(varDecl.slot, isInc ? intAmt : -intAmt);
          if (isResultUsed && !isPostfix) {
            loadVar(varDecl);
            convertTo(type, null, false, operator);
          }
        }
        break;
      case LONG:
        incOrDec.accept(() -> { mv.visitInsn(isInc ? LADD : LSUB); popType(); });
        break;
      case DOUBLE:
        incOrDec.accept(() -> { mv.visitInsn(isInc ? DADD : DSUB); popType(); });
        break;
      case DECIMAL:
        incOrDec.accept(() -> invokeMethod(isInc ? BIG_DECIMAL_ADD_METHOD : BIG_DECIMAL_SUBTRACT_METHOD));
        break;
      case ANY:
      case STRING:
      case LIST:
        // When we don't know the type
        loadVar(varDecl);
        if (amount == null) {
          swap();
        }
        incOrDecValue(isInc, amount, operator);
        convertTo(varDecl.type, identifierExpr, false, operator);
        if (isResultUsed && !isPostfix) {
          dupVal();
        }
        storeVar(varDecl);
        break;
      case MAP:   // Only get here if rhs is const but Map literals are not const at the moment so this shouldn't happen
      default:
        throw new IllegalStateException("Internal error: unexpected type " + varDecl.type);
    }
  }

  /**
   * Increment or decrement by given amount the current value on the stack.
   * If amount is null then amount to inc/dec is also on the stack.
   * @param isInc    true if doing inc (false for dec)
   * @param amount   amount to inc/dec or null if value is already on the stack
   * @param operator the increment or decrement operator
   */
  private void incOrDecValue(boolean isInc, Object amount, Token operator) {
    expect(1);
    if (peek().is(ANY, STRING, LIST)) {
      if (amount != null) {
        // Special case if amount is 1
        if (amount instanceof Integer && (int)amount == 1) {
          // Note we could actually have a String or List when doing x = x + 1 or x++ or x+= 1
          // so we pass in the operator so we can work out whether we have an error or not
          // since a String or List with ++ should be an error
          loadConst(RuntimeUtils.getOperatorType(operator.getType()));
          loadConst(!insideTryCatchNullError());
          loadLocation(operator);
          invokeMethod(isInc ? RuntimeUtils.INC_NUMBER_METHOD : RuntimeUtils.DEC_NUMBER_METHOD);
          return;
        }

        loadConst(amount);
        box();
      }

      // Invoke binary + or - as needed
      loadConst(RuntimeUtils.getOperatorType(isInc ? PLUS : MINUS));
      loadConst(RuntimeUtils.getOperatorType(operator.getType()));
      loadConst(classCompiler.context.minScale);
      loadConst(!insideTryCatchNullError());
      loadConst(classCompiler.source);
      loadConst(operator.getOffset());
      invokeMethod(isInc ? RuntimeUtils.PLUS_METHOD : RuntimeUtils.MINUS_METHOD);
      return;
    }

    if (amount != null) {
      loadConst(valueOf(peek(), 1));
    }
    switch (peek().getType()) {
      case BYTE:    mv.visitInsn(isInc ? IADD : ISUB);
                    _loadConst(255);
                    mv.visitInsn(IAND);
                    popType();
                    break;
      case INT:     mv.visitInsn(isInc ? IADD : ISUB);   popType();      break;
      case LONG:    mv.visitInsn(isInc ? LADD : LSUB);   popType();      break;
      case DOUBLE:  mv.visitInsn(isInc ? DADD : DSUB);   popType();      break;
      case DECIMAL: invokeMethod(isInc ? BIG_DECIMAL_ADD_METHOD : BIG_DECIMAL_SUBTRACT_METHOD);
      default:      throw new IllegalStateException("Internal error: unexpected type " + peek());
    }
  }

  private void convertToString() {
    if (peek().is(STRING)) {
      return;
    }
    Label end = null;
    if (peek().isPrimitive()) {
      box();
    }
    invokeMethod(RuntimeUtils.TO_STRING_METHOD);
    if (end != null) {
      mv.visitLabel(end);
    }
  }

  private void convertToStringOrNull() {
    if (peek().is(STRING)) {
      return;
    }
    if (peek().isPrimitive()) {
      box();
    }
    invokeMethod(RuntimeUtils.TO_STRING_OR_NULL_METHOD);
  }

  private Void castToString(SourceLocation location) {
    expect(1);
    if (peek().is(STRING)) {
      return null;
    }
    Label end = null;
    if (peek().isPrimitive()) {
      box();
    }
    loadLocation(location);
    invokeMethod(RuntimeUtils.CAST_TO_STRING_METHOD);
    if (end != null) {
      mv.visitLabel(end);
    }
    return null;
  }

  void isInstanceOf(JactlType... types) {
    if (types.length == 1) {
      isInstanceOf(types[0]);
      return;
    }
    Label isTrue = new Label();
    for (JactlType type: types) {
      dupVal();
      isInstanceOf(type);
      mv.visitJumpInsn(IFNE, isTrue);
      popType();
    }
    _loadConst(false);
    Label end = new Label();
    mv.visitJumpInsn(GOTO, end);
    mv.visitLabel(isTrue);
    loadConst(true);
    mv.visitLabel(end);
    swap();
    popVal();
  }

  private void isInstanceOf(JactlType type) {
    expect(1);
    if (type.is(ARRAY) && type.getArrayElemType() == null) {
      // Just want to know if we have an array and don't care about the actual type
      emitIf(false, IfTest.IS_NOTNULL,
             () -> dupVal(),
             () -> {
               invokeMethod(OBJECT_GET_CLASS_METHOD);
               invokeMethod(CLASS_IS_ARRAY_METHOD);
             },
             () -> { popVal(); loadConst(false); });
    }
    else {
      mv.visitTypeInsn(INSTANCEOF, type.boxed().getInternalName());
    }
    popType();
    pushType(BOOLEAN);
  }

  private void isInstanceOf(Class clss) {
    expect(1);
    mv.visitTypeInsn(INSTANCEOF, Type.getInternalName(clss));
    popType();
    pushType(BOOLEAN);
  }

  private void throwIfNull(String msg, SourceLocation location) {
    expect(1);
    _dupVal();
    Label isNotNull = new Label();
    mv.visitJumpInsn(IFNONNULL, isNotNull);
    _popVal();
    throwNullError(msg, location);
    mv.visitLabel(isNotNull);
  }

  private void throwIfNotNumber(String msg, SourceLocation location) {
    expect(1);
    _dupVal();
    mv.visitTypeInsn(INSTANCEOF, Utils.NUMBER_INTERNAL);
    Label isNumber = new Label();
    mv.visitJumpInsn(IFNE, isNumber);
    _popVal();
    throwError(msg, location);
    mv.visitLabel(isNumber);
  }

  private void throwNullError(String msg, SourceLocation location) {
    mv.visitTypeInsn(NEW, "io/jactl/runtime/NullError");
    mv.visitInsn(DUP);
    _loadConst(msg);
    _loadLocation(location);
    // Don't capture stack traces if wrapped in a try/catch(NullError)
    boolean captureStack = !insideTryCatchNullError();
    _loadConst(captureStack);
    mv.visitMethodInsn(INVOKESPECIAL, "io/jactl/runtime/NullError", "<init>", "(Ljava/lang/String;Ljava/lang/String;IZ)V", false);
    mv.visitInsn(ATHROW);
  }

  private boolean insideTryCatchNullError() {
    return nestedTryCatchNullError > 0;
  }

  /**
   * Throw error if false and preprend class name of stack arg to message.
   * Expect value stack: ...,value,true/false
   * If true then stack will be: ...,value
   * If false then value and boolean consumed and RuntimeError thrown,
   */
  private void _throwIfFalseWithClassName(String msg, SourceLocation location) {
    Label isTrue = new Label();
    mv.visitJumpInsn(IFNE, isTrue);
    mv.visitMethodInsn(INVOKESTATIC, "io/jactl/runtime/RuntimeUtils", RuntimeUtils.CLASS_NAME_OF, "(Ljava/lang/Object;)Ljava/lang/String;", false);
    _loadConst(msg);
    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false);
    int temp = stack.allocateSlot(STRING);
    _storeLocal(temp);
    mv.visitTypeInsn(NEW, "io/jactl/runtime/RuntimeError");
    mv.visitInsn(DUP);
    _loadLocal(temp);
    _loadLocation(location);
    mv.visitMethodInsn(INVOKESPECIAL, "io/jactl/runtime/RuntimeError", "<init>", "(Ljava/lang/String;Ljava/lang/String;I)V", false);
    mv.visitInsn(ATHROW);
    mv.visitLabel(isTrue);
    stack.freeSlot(temp);
  }

  /**
   * Throw error preprend class name of stack arg to message.
   * Expect value stack: ...,value
   */
  void _throwWithClassName(String msg, SourceLocation location) {
    mv.visitMethodInsn(INVOKESTATIC, "io/jactl/runtime/RuntimeUtils", RuntimeUtils.CLASS_NAME_OF, "(Ljava/lang/Object;)Ljava/lang/String;", false);
    _loadConst(msg);
    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "concat", "(Ljava/lang/String;)Ljava/lang/String;", false);
    int temp = stack.allocateSlot(STRING);
    _storeLocal(temp);
    mv.visitTypeInsn(NEW, "io/jactl/runtime/RuntimeError");
    mv.visitInsn(DUP);
    _loadLocal(temp);
    _loadLocation(location);
    mv.visitMethodInsn(INVOKESPECIAL, "io/jactl/runtime/RuntimeError", "<init>", "(Ljava/lang/String;Ljava/lang/String;I)V", false);
    mv.visitInsn(ATHROW);
    stack.freeSlot(temp);
  }

  void throwError(String msg, SourceLocation location) {
    mv.visitTypeInsn(NEW, Utils.RUNTIME_ERROR_INTERNAL);
    mv.visitInsn(DUP);
    _loadConst(msg);
    _loadLocation(location);
    mv.visitMethodInsn(INVOKESPECIAL, "io/jactl/runtime/RuntimeError", "<init>", "(Ljava/lang/String;Ljava/lang/String;I)V", false);
    mv.visitInsn(ATHROW);
  }

  /**
   * Throw RuntimeError with given message prepended to string that is on stack.
   * <p>Expect stack: ...,string</p>
   * @param msg       message to prepend to string
   * @param location
   */
  private void _throwErrorWithString(String msg, SourceLocation location) {
    mv.visitTypeInsn(NEW, Utils.RUNTIME_ERROR_INTERNAL);
    mv.visitInsn(DUP_X1);
    mv.visitInsn(SWAP);
    _loadConst(msg);
    mv.visitInsn(SWAP);
    invokeMethod(STRING_CONCAT_METHOD);
    _loadLocation(location);
    mv.visitMethodInsn(INVOKESPECIAL, "io/jactl/runtime/RuntimeError", "<init>", "(Ljava/lang/String;Ljava/lang/String;I)V", false);
    mv.visitInsn(ATHROW);
  }

  /**
   * Throw RuntimeError with given message prepended to string that is on stack.
   * String on stack may be null in which case we don't concatenate it.
   * <p>Expect stack: ...,string</p>
   * @param msg       message to prepend to string
   * @param location
   */
  private void throwErrorWithStringOrNull(String msg, SourceLocation location) {
    _loadConst(msg);
    _loadLocation(location);
    mv.visitMethodInsn(INVOKESTATIC, "io/jactl/runtime/RuntimeUtils", RuntimeUtils.ERROR_WITH_MSG,
                       "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)Lio/jactl/runtime/RuntimeError;", false);
    mv.visitInsn(ATHROW);
  }

  private void _throwErrorWithInt(String msg, SourceLocation location) {
    int intSlot = stack.allocateSlot(INT);
    _storeLocal(intSlot);
    mv.visitTypeInsn(NEW, Utils.RUNTIME_ERROR_INTERNAL);
    mv.visitInsn(DUP);
    loadConst(msg);
    loadLocal(intSlot);
    invokeMethod(INTEGER_TO_STRING_METHOD);
    invokeMethod(STRING_CONCAT_METHOD);
    popType();
    _loadLocation(location);
    mv.visitMethodInsn(INVOKESPECIAL, "io/jactl/runtime/RuntimeError", "<init>", "(Ljava/lang/String;Ljava/lang/String;I)V", false);
    mv.visitInsn(ATHROW);
    stack.freeSlot(intSlot);
  }

  /**
   * Emit code for a try/catch statement.
   * We use the checkStacksMatch flag to determine whether the stacks need to match after both the try
   * and catch blocks. Usually they have to be the same or the JVM will complain during class validation
   * but if the catch block always throws an exception (for example) then the two do not need to be the
   * same.
   *
   * @param exceptionClass   the class to catch
   * @param checkStacksMatch true if we should validate stacks are the same for both try and catch blocks
   * @param tryBlock         Runnable that emits code for the try block
   * @param catchBlock       Runnable that emits code for the catch block
   */
  void tryCatch(Class exceptionClass, boolean checkStacksMatch, Runnable tryBlock, Runnable catchBlock) {
    // We need to check for any values that are on the stack at the point that the try/catch
    // is to be used since the JVM will discard these values if an exception is thrown and
    // will leave just the exception on the stack at the point the exception is caught.
    // If we have values on the stack we save them in temp locations and then put them back
    // onto the stack for the try block to use. After the catch we also restore them so that
    // code in the catch block has the same stack as the code in the try block.
    if (checkStacksMatch) {
      // If stacks need to match then we need to make sure that we preserve the stack in locals
      // so we can restore after the catch
      stack.convertStackToLocals();
    }

    // If we were in a try/catch then terminate previous one (we will reinstate later)
    if (tryCatches.size() > 0) {
      mv.visitLabel(tryCatches.peek().tryBlockEnd);
    }

    Label blockStart = new Label();
    Label blockEnd   = new Label();
    Label catchLabel = new Label();
    mv.visitTryCatchBlock(blockStart, blockEnd, catchLabel, Type.getInternalName(exceptionClass));

    tryCatches.push(new TryCatch(exceptionClass, blockEnd, catchLabel));
    if (exceptionClass.equals(NullError.class)) {
      nestedTryCatchNullError++;
    }

    mv.visitLabel(blockStart);   // :blockStart

    // It is possible that we have two conditional expressions nested such that we end the first try block without
    // any instructions in it before starting the nested block. This causes a bytecode validation error so we insert
    // a NOP just to make sure that this can't happen.
    mv.visitInsn(NOP);

    LocalTypes preTryState = stack.copy();
    tryBlock.run();
    LocalTypes postTryState = stack.copy();

    TryCatch myTryCatch = tryCatches.pop();
    if (myTryCatch.catchClass.equals(NullError.class)) {
      nestedTryCatchNullError--;
    }

    Label after = new Label();
    mv.visitJumpInsn(GOTO, after);
    mv.visitLabel(myTryCatch.tryBlockEnd);     // :blockEnd
    mv.visitLabel(catchLabel);                 // :catchLabel

    // If we were already in a try/catch then restore the previous try catch
    if (tryCatches.size() > 0) {
      TryCatch tryCatch = tryCatches.peek();
      Label newStart = new Label();
      Label newEnd = new Label();
      tryCatch.tryBlockEnd = newEnd;
      mv.visitTryCatchBlock(newStart, tryCatch.tryBlockEnd, tryCatch.catchBlock, Type.getInternalName(exceptionClass));
      mv.visitLabel(newStart);
    }

    // Since the catch block runs with the stack being wiped we need to simulate the same
    // thing with our type stack to track what would be happening on the JVM stack. We also
    // verify that the stack at the end of the try block and the stack at the end of the
    // catch block look the same otherwise we will have problems with the JVM code validation
    // that expects that the stack is the same at any point where two different code paths
    // meet, irrespective of which path was chosen.
    // We save the type stack we have after the try block and restore the stack ready for the
    // catch block.
    stack = preTryState;
    pushType(exceptionClass);
    catchBlock.run();
    mv.visitLabel(after);

    // Validate that the two stacks are the same
    if (checkStacksMatch) {
      assert stack.stacksEqual(postTryState) : "Stack after try does not match stack after catch:\n  tryStack=" + postTryState + "\n  catchStack=" + stack;
      stack.makeSameAs(postTryState, 0);   // Make sure maxIndex is tracked properly
    }
    else {
      // Use the post try block stack if they don't need to match
      stack = postTryState;
    }
  }

  /**
   * Emit code for an async call. We need to capture our state (stack and locals) before
   * invoking the potentially async code so that if it throws a Continuation exception
   * we can then store our state in a Continuation for later resumption.
   * <p>There are two runnables passed to this function:</p>
   * <ul>
   * <li>compileArgs: a runnable that emits code that compiles the arguments for the function</li>
   * <li>invoker:     a runnable that emits the code for the actual invocation</li>
   * </ul>
   * <p>The reason for needing two runnables is that the code for the arguments does not need to be wrapped in the
   * try/catch that we need for the async function invocation. If an argument expression has its own async invocation
   * then that will be dealt with during the argument expression compilation separately. By splitting into two runnables
   * we can insert the try/catch in the right place.</p>
   * <p>Note that the stack values for the arguments are not restored on resumption since the arguments are consumed by
   * the function invocation itself.</p>
   * <p>We also allow a number to be passed that indicates how many of the existing stack values form part of the
   * arguments for the function invocation. Usually this is 0 but there are occasions where the result of a previous
   * call is used as an argument to a subsequent async call. We need to be aware of this so that we don't restore
   * those argument stack values after a continue.</p>
   * <p>
   * NOTE: the code for restoring state is put in a Runnable and added to this.asyncStateRestorations. The code is
   * emitted at the end of the method generation in a switch statement that restores state and then jumps back
   * to the corresponding label that has been added to this.asyncLocations (one label per Runnable).
   * </p>
   * @param isAsync                true if async invocation required
   * @param returnType             the type that the invoked function returns
   * @param numArgsAlreadyOnStack  how many arguments for call are already on the stack
   * @param location               caller location
   * @param compileArgs            Runnable that emits code for compiling expressions for the args
   * @param invoker                Runnable that emits code for the method/function invocation
   */
  void invokeMaybeAsync(boolean isAsync, JactlType returnType, int numArgsAlreadyOnStack, Location location, Runnable compileArgs, Runnable invoker) {
    if (!isAsync) {
      compileArgs.run();
      invoker.run();
      return;
    }
    invokeAsync(returnType, numArgsAlreadyOnStack, location, compileArgs, invoker);
  }

  void invokeAsync(JactlType returnType, int numArgsAlreadyOnStack, Location location, Runnable compileArgs, Runnable invoker) {
    assert longArr != -1 && objArr != -1 : "Async code in method that is not marked as async: " + classCompiler.className + "." + methodName;

    // We need to preserve our stack and locals so that when we are resumed we can restore these
    // values as they were when we were suspended.
    // We first convert all values on the stack into locals.
    // We need to create two arrays to store our locals in:
    //  - one for all the primitives, and
    //  - one for al the objects
    // Note that we store boolean, int, long, and double values all in an array of longs.
    // We create two arrays of the same length and then we have a consistent indexing across both
    // arrays. The type of the local var dictates which array it is stored in (meaning that there
    // is always a wasted entry in the other array for every stack/local var). Note that the indexes
    // of the locals will not match because we use two slots for long/double in locals but only one
    // slot in the long[].
    // NOTE: we don't bother with preserving the "this" (if non-static) and the Continuation
    // object since the method handle will be bound to "this" and the Continuation is supplied
    // when resuming so the current value (usually null) is irrelevant.
    stack.convertStackToLocalsExcept(numArgsAlreadyOnStack);

    // Compile the args to the function before starting the try/catch block since the async part is in the
    // invocation of the function. If the args compilation requires async behaviour then it will take care
    // of it when compiling the expression for the argument.
    compileArgs.run();
    LocalTypes savedState = stack.copy();

    Label blockStart = new Label();
    Label blockEnd   = new Label();
    Label catchLabel = new Label();
    mv.visitTryCatchBlock(blockStart, blockEnd, catchLabel, Utils.CONTINUATION_INTERNAL);

    mv.visitLabel(blockStart);   // :blockStart
    final int methodLocation = asyncLocations.size();
    Label     continuation   = new Label();
    asyncLocations.add(continuation);

    // If we are script main then we have globalVars param which we don't need to restore
    int globalsVar = methodFunDecl.globalsVar();

    // Add a runnable for this continuation that restores state. This will be invoked in switch statement that is
    // run when resuming (see MethodCompiler::compile()) before jumping back to place in code where we resume from.
    Runnable restoreState = () -> {
      savedState.restoreLocals(continuationVar, globalsVar, longArr, objArr, classCompiler.context);
    };
    asyncStateRestorations.add(restoreState);

    invoker.run();

    Label after = new Label();
    mv.visitJumpInsn(GOTO, after);
    mv.visitLabel(blockEnd);     // :blockEnd

    mv.visitLabel(catchLabel);   // :catchLabel
    savedState.saveLocals(continuationVar, globalsVar, longArr, objArr, classCompiler.context);
    mv.visitTypeInsn(NEW, "io/jactl/runtime/Continuation");

    // Move copy of new Continuation to before current one and then swap to get order we want
    // We have     : ...,caughtCont,newCont
    // after dup_x1: ...,newCont,caughtCont,newCont
    // after swap  : ...,newCont,newCont,caughtCont
    mv.visitInsn(DUP_X1);
    mv.visitInsn(SWAP);

    _loadClassField(classCompiler.internalName, Utils.continuationHandle(methodFunDecl.functionDescriptor.implementingMethod), FUNCTION, true);
    if (!methodFunDecl.isStatic()) {
      _loadLocal(0);    // this
      mv.visitMethodInsn(INVOKEVIRTUAL, "io/jactl/runtime/JactlMethodHandle", "bindTo", "(Ljava/lang/Object;)Lio/jactl/runtime/JactlMethodHandle;", false);
    }
    _loadConst(methodLocation);
    _loadLocal(longArr);
    _loadLocal(objArr);
    mv.visitMethodInsn(INVOKESPECIAL, "io/jactl/runtime/Continuation", "<init>", "(Lio/jactl/runtime/Continuation;Lio/jactl/runtime/JactlMethodHandle;I[J[Ljava/lang/Object;)V", false);
    if (methodFunDecl.isScriptMain) {
      mv.visitInsn(DUP);
      _loadLocal(0);
      mv.visitMethodInsn(INVOKEVIRTUAL, Utils.CONTINUATION_INTERNAL, "setScriptInstance", Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.JACTL_SCRIPT_OBJECT_TYPE), false);
    }
    mv.visitInsn(ATHROW);

    mv.visitLabel(continuation);       // :continuation
    // Convert result to return type of function we invoked.
    loadLocal(continuationVar);
    invokeMethod(Continuation.GET_RESULT_METHOD);
    if (returnType.isBoxed() && peek().is(returnType.unboxed())) {
      box();
    }
    else
    if (returnType.isPrimitive()) {
      convertTo(returnType, null, false, location);
    }
    else {
      checkCast(returnType);
    }
    popType();

    refreshAllAliases();
    mv.visitLabel(after);              // :after
  }

  boolean asyncEnabled() {
    return classCompiler.context.isAsync;
  }

  private void insertDebug(String info) {
    _loadConst(null);
    _loadConst(info);
    mv.visitMethodInsn(INVOKESTATIC, Utils.RUNTIME_UTILS_INTERNAL, "debugBreakPoint",
                       Type.getMethodDescriptor(Utils.BOOLEAN_TYPE,
                                                Utils.OBJECT_TYPE,
                                                Utils.STRING_TYPE),
                       false);
    mv.visitInsn(POP);
  }

  private void insertDebug(String info, Runnable data) {
    data.run();
    _loadConst(info);
    mv.visitMethodInsn(INVOKESTATIC, Utils.RUNTIME_UTILS_INTERNAL, RuntimeUtils.DEBUG_BREAK_POINT,
                       Type.getMethodDescriptor(Utils.OBJECT_TYPE,
                                                Utils.OBJECT_TYPE,
                                                Utils.STRING_TYPE),
                       false);
    mv.visitInsn(POP);
  }

  //////////////////////////////////////////////////////

  // = Method invocation

  private void invokeUserFunction(Expr.Call expr, Expr.FunDecl funDecl, FunctionDescriptor func) {
    // We invoke wrapper if we don't have enough args and any missing ones have non-trivial defaults
    boolean invokeWrapper = Utils.isInvokeWrapper(expr.args, expr.validateArgsAtCompileTime, func);

    // We need to get any HeapLocals that need to be passed in so we can check if we have access to them
    Collection<Expr.VarDecl> heapLocals = (invokeWrapper ? funDecl.wrapper.heapLocals : funDecl.heapLocals).values();

    // Get varDecl for location of HeapLocal that we need for the function we are invoking
    Function<Expr.VarDecl,Pair<String,Expr.VarDecl>> getVarDecl = p -> {
      String name = p.name.getStringValue();
      return p.owner == methodFunDecl ? new Pair(name, p.originalVarDecl)
                                      : new Pair(name, methodFunDecl.heapLocals.get(p.originalVarDecl));
    };

    boolean haveBadVars = false;
    List<Pair<String, Expr.VarDecl>> varDeclPairs = new ArrayList<>();
    for (Expr.VarDecl heapLocal : heapLocals) {
      Pair<String, Expr.VarDecl> pair = getVarDecl.apply(heapLocal);
      varDeclPairs.add(pair);
      if (pair.second == null) {
        haveBadVars = true;
      }
    }

    // Make sure either we have variable already in our heap local params or we are the function where
    // the heap local param we need was declared.
    if (haveBadVars) {
      List<String> badVars = varDeclPairs.stream().filter(vp -> vp.second == null).map(vp -> vp.first).collect(Collectors.toList());
      boolean plural = badVars.size() > 1;
      error("Function " + funDecl.nameToken.getStringValue() + " closes over variable" +
            (plural?"s ":" ") + String.join(",", badVars.toArray(new String[badVars.size()])) +
            " that " + (plural?"have":"has") + " not yet been initialised", funDecl.location);
    }

    invokeMaybeAsync(func.isAsync(), invokeWrapper ? ANY : func.returnType, 0, expr.location,
                     () -> {
                       if (!func.isStaticImplementation) {
                         // Load this
                         loadLocal(0);
                       }

                       // Now load the HeapLocals onto the stack
                       varDeclPairs.forEach(p -> loadLocal(p.second.slot));

                       if (invokeWrapper) {
                         loadNullContinuation();
                         loadLocation(expr.location);
                         loadArgsAsObjectArr(expr.args);
                       }
                       else {
                         // If invoking directly and async function then load null for the Continuation
                         if (func.isAsync()) {
                           loadNullContinuation();
                         }
                         for (int i = 0; i < expr.args.size(); i++) {
                           Expr arg = expr.args.get(i);
                           Expr.VarDecl paramDecl = funDecl.parameters.get(i).declExpr;
                           desiredType = paramDecl.type;
                           compile(arg);
                           castTo(paramDecl.type, arg, !arg.type.isPrimitive(), arg.location);
                           if (paramDecl.isPassedAsHeapLocal) {
                             box();
                             newInstance(HEAPLOCAL);
                             int temp = stack.allocateSlot(HEAPLOCAL);
                             dupType();
                             storeLocal(temp);
                             swap();
                             invokeMethod(HeapLocal.SET_VALUE_METHOD);
                             loadLocal(temp);
                             stack.freeSlot(temp);
                           }
                         }
                         if (!invokeWrapper) {
                           // Add missing optional args
                           for (int i = expr.args.size(); i < func.defaultVals.length; i++) {
                             Expr.VarDecl paramDecl  = funDecl.parameters.get(i).declExpr;
                             Object       defaultVal = func.defaultVals[i];
                             assert defaultVal != NON_TRIVIAL;
                             loadConst(defaultVal);
                             if (defaultVal != null) {
                               convertTo(paramDecl.type, null, !peek().isPrimitive(), expr.location);
                             }
                           }
                         }
                       }
                     },
                     () -> invokeUserMethod(invokeWrapper ? funDecl.wrapper : funDecl)
    );
  }

  private void invokeBuiltinFunction(Expr.Call expr, JactlFunction func) {
    // We invoke wrapper for named args or if we don't have enough args since it will fill
    // in missing values for optional parameters. We need last param to be of type Object[]
    // since this means varArgs.
    List<JactlType> paramTypes = func.paramTypes;
    boolean         varArgs    = func.isVarArgs;
    int nonVarArgCount = varArgs ? paramTypes.size() - 1
                                 : paramTypes.size();
    boolean invokeWrapper = Utils.isNamedArgs(expr.args);

    if (invokeWrapper) {
      // Add location types to the front
      paramTypes = Utils.listOf(CONTINUATION, STRING, INT, OBJECT_ARR);
      List<JactlType> finalParamTypes = paramTypes;

      invokeMaybeAsync(func.isAsync() && asyncEnabled(), func.returnType, 0, expr.location,
                       () -> {
                         loadClassField(func.getWrapperHandleClassName(), func.wrapperHandleField, FUNCTION, true);
                         loadNullContinuation();         // Continuation
                         loadLocation(expr.location);
                         loadArgsAsObjectArr(expr.args);
                       },
                       () -> {
                         invokeMethodHandle();
                         checkCast(func.returnType.boxed());
                         if (func.returnType.isPrimitive()) {
                           unbox(expr);
                         }
                       });
    }
    else {
      if (func.needsLocation || func.isAsync()) {
        // Add location types to the front
        List<JactlType> newParamTypes = new ArrayList<>(paramTypes.size() + (func.needsLocation ? 2 : 0) + (func.isAsync() ? 1 : 0));
        if (func.isAsync()) {
          newParamTypes.add(CONTINUATION);
        }
        if (func.needsLocation) {
          newParamTypes.add(STRING);
          newParamTypes.add(INT);
        }
        newParamTypes.addAll(paramTypes);
        paramTypes = newParamTypes;
      }
      List<JactlType> finalParamTypes = paramTypes;

      invokeMaybeAsync(expr.isAsync, func.returnType, 0, expr.location,
                       () -> {
                         int param = 0;
                         if (func.isAsync()) {
                           loadNullContinuation();    // Continuation
                           param++;
                         }
                         if (func.needsLocation) {
                           loadLocation(expr.location);
                           param += 2;
                         }

                         int argIdx = 0;
                         for (; argIdx < nonVarArgCount; argIdx++, param++) {
                           JactlType paramType = finalParamTypes.get(param);
                           desiredType = paramType;
                           if (argIdx < expr.args.size()) {
                             Expr arg = expr.args.get(argIdx);
                             compile(arg);
                             convertTo(paramType, arg, !arg.type.isPrimitive(), arg.location);
                           }
                           else {
                             loadConst(func.getDefaultValue(argIdx));
                             convertTo(paramType, null, !peek().isPrimitive(), expr.location);
                           }
                         }

                         // Load the rest of the args (could be none) as var args into Object[]
                         if (varArgs) {
                           loadArgsAsObjectArr(expr.args.subList(argIdx, expr.args.size()));
                         }
                       },
                       () -> invokeMethod(func, finalParamTypes, false));
    }

    checkTimeout(func, expr.location);
  }

  /**
   * Expect on stack: ...,methodHandle, continuation, source, offset, Object[]
   */
  private void invokeMethodHandle() {
    invokeMethod(JactlMethodHandle.INVOKE_METHOD);
  }

  void invokeMethodHandle(List<JactlType> stackTypes, Location location) {
    invokeMethodHandle(classCompiler.context.invokeDynamic, stackTypes, location);
  }
  
  void invokeMethodHandle(boolean useInvokeDynamic, List<JactlType> stackTypes, Location location) {
    if (!useInvokeDynamic) {
      // Fallback to old way
      invokeMethod(JactlMethodHandle.INVOKE_METHOD);
      return;
    }
    expect(stackTypes.size());
    Handle bsmHandle = new Handle(H_INVOKESTATIC, Type.getInternalName(InvokeDynamicBootstrap.class), "bootstrap",
                                  "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;Ljava/lang/String;I)Ljava/lang/invoke/CallSite;",
                                  false);
    MethodType methodType = getMethodType(Object.class, stackTypes);
    mv.visitInvokeDynamicInsn("invokeMethodHandle", methodType.toMethodDescriptorString(), bsmHandle, location.getSource(), location.getOffset());
    popType(stackTypes.size());
    pushType(ANY);
  }

  void invokeMethod(Class<?> clss, String methodName, Class<?>... paramTypes) {
    Method method = findMethod(clss, methodName, paramTypes);
    invokeMethod(clss, method, getTypeFromClass(method.getReturnType()));
  }
  
  void invokeMethod(MethodRef methodRef) {
    invokeMethod(methodRef.declaringClassInternal, methodRef.method, methodRef.getReturnType(classCompiler.context), methodRef.methodDescriptor, methodRef.methodName, methodRef.isStatic, false, methodRef.isInterface, methodRef.parameterTypes); 
  }
  
  void invokeMethod(Method method) {
    invokeMethod(method.getDeclaringClass(), method, getTypeFromClass(method.getReturnType()));
  }
  
  void invokeMethod(Class<?> clss, Executable method, JactlType returnType) {
    boolean isConstructor = method instanceof Constructor;
    String descriptor = isConstructor ? Type.getConstructorDescriptor((Constructor) method)
                                      : Type.getMethodDescriptor((Method) method);
    String methodName = isConstructor ? JACTL_JAVA_INIT : method.getName();
    boolean isInterface = clss.isInterface();
    invokeMethod(Type.getInternalName(clss), method, returnType, descriptor, methodName, Modifier.isStatic(method.getModifiers()), isConstructor, isInterface, method.getParameterTypes());
  }
  
  void invokeMethod(String internalClassName, Executable method, JactlType returnType, String methodDescriptor, String methodName, boolean isStatic, boolean isConstructor, boolean isInterface, Class<?>[] paramTypes) {
    if (isStatic) {
      expect(paramTypes.length);
      mv.visitMethodInsn(INVOKESTATIC, internalClassName, methodName, methodDescriptor, false);
      popType(paramTypes.length);
    }
    else {
      expect(paramTypes.length + 1);
      int invocationType = isConstructor ? INVOKESPECIAL
                                         : isInterface ? INVOKEINTERFACE
                                                       : INVOKEVIRTUAL;
      mv.visitMethodInsn(invocationType, internalClassName, methodName, methodDescriptor, isInterface);
      popType(paramTypes.length + 1);
    }
    if (!returnType.is(VOID)) {
      pushType(returnType);
    }
  }

  /**
   * Search class for method for given name and given parameter types. If parameter types not supplied
   * then expects that there is only one method of given name.
   * @param clss       class containing method
   * @param methodName name of the method
   * @param paramTypes optional array of paramter types to narrow down search if multiple methods
   */
  private Method findMethod(Class<?> clss, String methodName, Class<?>... paramTypes) {
      return methodCache.computeIfAbsent(clss.getName() + "#" + methodName + Arrays.toString(paramTypes), k -> {
        try {
          return clss.getDeclaredMethod(methodName, paramTypes);
        }
        catch (NoSuchMethodException e) {
          throw new IllegalStateException("Internal error: could not find static method " + methodName + " for class " +
                                          clss.getName() + " with param types " + Arrays.toString(paramTypes));
        }
      });
  }
  
  private static ConcurrentHashMap<String,Method> methodCache = new ConcurrentHashMap<>();

  private void invokeUserMethod(Expr.FunDecl funDecl) {
    // Note: param types can include heap locals if funDecl has any
    invokeMethod(funDecl.functionDescriptor, methodParamTypes(funDecl), false);
  }

  private void invokeMethod(FunctionDescriptor functionDescriptor, boolean isInvokeSpecial) {
    // Note: param types based solely off functionDescriptor so no support for heap locals with this call
    invokeMethod(functionDescriptor, functionDescriptor.methodParamTypes(), isInvokeSpecial);
  }

  private void invokeMethod(FunctionDescriptor functionDescriptor, List<JactlType> paramTypes, boolean isInvokeSpecial) {
    if (!isInvokeSpecial && !functionDescriptor.isWrapper && functionDescriptor.inlineMethod != null) {
      // Invoke method for generating code inline
      try {
        int stackCount = paramTypes.size() + (functionDescriptor.isStaticImplementation ? 0 : 1);
        expect(stackCount);
        functionDescriptor.inlineMethod.invoke(null, this.mv);
        popType(stackCount);
        pushType(functionDescriptor.returnType);
      }
      catch (IllegalAccessException|InvocationTargetException e) {
        throw new IllegalStateException("Error invoking inlining method for " + functionDescriptor.name + ": " + e.getMessage(), e);
      }
    }
    else {
      invokeMethod(functionDescriptor.isStaticImplementation,
                   isInvokeSpecial, functionDescriptor.implementingClassName == null ? classCompiler.internalName : functionDescriptor.implementingClassName,
                   functionDescriptor.implementingMethod,
                   functionDescriptor.returnType,
                   paramTypes,
                   functionDescriptor.getMethodDescriptor(functionDescriptor.returnType, paramTypes));
      if (functionDescriptor.isWrapper) {
        // Convert Object returned by wrapper back into return type of the function
        checkCast(functionDescriptor.returnType.boxed());
      }
    }
  }

  private void invokeMethod(boolean isStatic, boolean isInvokeSpecial, String internalClassName, String methodName, JactlType returnType, List<JactlType> paramTypes, String methodDescriptor) {
    int stackCount = paramTypes.size() + (isStatic ? 0 : 1);
    expect(stackCount);
    mv.visitMethodInsn(isStatic ? INVOKESTATIC
                                : isInvokeSpecial ? INVOKESPECIAL
                                                  : INVOKEVIRTUAL,
                       internalClassName,
                       methodName,
                       methodDescriptor,
                       false);
    popType(stackCount);
    pushType(returnType);
  }

  private void loadArgsAsObjectArr(List<Expr> args) {
    _loadConst(args.size());
    mv.visitTypeInsn(ANEWARRAY, "java/lang/Object");
    pushType(OBJECT_ARR);
    for (int i = 0; i < args.size(); i++) {
      dupVal();
      loadConst(i);
      compile(args.get(i));
      expect(3);
      box();
      mv.visitInsn(AASTORE);
      popType(3);  // arr + index + value
    }
  }

  private boolean isParam(Stmt st) {
    return st instanceof Stmt.VarDecl &&
           ((Stmt.VarDecl) st).declExpr.isParam;
  }

  //////////////////////////////////////////////////////

  // = Local variables

  /**
   * Define a variable. It will either be a field, a local slot variable, or a heap variable
   * if it has been closed over.
   * For local vars of type long and double we use two slots. All others use one slot.
   */
  void defineVar(Expr.VarDecl var) {
    // Note that we predefine nested functions so to make sure we don't redefine them just check to make sure
    // we don't already have a slot allocated
    if (var.isGlobal || var.slot != -1) {
      return;   // Nothing to do for globals or vars that already have a slot
    }

    JactlType type = var.isHeapLocal ? HEAPLOCAL : var.type;
    if (var.isExplicitParam && !var.isPassedAsHeapLocal && !methodFunDecl.isWrapper) {
      type = var.type;
    }
    var.slot = stack.allocateSlot(type, var.isParam);

    if (type.is(HEAPLOCAL) && !var.isPassedAsHeapLocal && !var.isParam) {
      // Store an empty HeapLocal into the slot if HEAPLOCAL and not already passed as HeapLocal parameter
      // Also creates debug label for variable
      allocateHeapLocal(var);
    }
    else if (!type.is(FUNCTION) && (!var.isHeapLocal || var.isPassedAsHeapLocal)) {
      // Create label for debug info unless we have a parameter about to be converted or we are a function
      // (because functions need to create bound method handle before creating label)
      mv.visitLabel(var.declLabel = new Label());   // Label for debugger
    }
  }

  /**
   * Undefine variable when no longer needed
   */
  void undefineVar(Expr.VarDecl varDecl, Label endBlock) {
    if (varDecl.slot == -1 || varDecl.isField) {
      return;
    }
    JactlType type = varDecl.isHeapLocal ? ANY : varDecl.type;
    if (!varDecl.name.getStringValue().startsWith(Utils.JACTL_PREFIX)) {
      // Add debug info for variables (but not internal ones)
      mv.visitLocalVariable(varDecl.name.getStringValue(), type.descriptor(), null,
                            varDecl.declLabel, endBlock, varDecl.slot);
    }
    stack.freeSlot(varDecl.slot);
    varDecl.slot = -1;
  }

  private void loadGlobals() {
    if (methodFunDecl.isScriptMain && !methodFunDecl.isAsync && !classCompiler.context.replMode) {
      // Get globals from parameter passed to us
      mv.visitVarInsn(ALOAD, methodFunDecl.globalsVar());
      pushType(MAP);
    }
    else if (classCompiler.classDecl.isScriptClass()) {
      loadLocal(0);
      loadClassField(classCompiler.internalName, Utils.JACTL_GLOBALS_NAME, MAP, false);
    }
    else if (classCompiler.context.classAccessToGlobals) {
      if (globalsVar == -1) {
        globalsVar = stack.allocateSlot(MAP);
        invokeMethod(RuntimeState.GET_CURRENT_GLOBALS_METHOD);
        storeLocal(globalsVar);
      }
      loadLocal(globalsVar);
    }
    else {
      throw new IllegalStateException("Internal error: Attempt to compile access to globals from Class when JactlContext.classAccessToGlobals() not set");
    }
  }

  private void loadClassConstant(Object obj) {
    String fieldName = classCompiler.classConstantNames.get(obj);
    if (fieldName == null) {
      throw new IllegalStateException("Internal error: missing class constant for constant value " + obj);
    }
    loadClassField(classCompiler.internalName, fieldName, classCompiler.context.typeFromClass(obj.getClass()), true);
  }

  void loadClassField(String internalClassName, String fieldName, JactlType type, boolean isStatic) {
    if (!isStatic) {
      expect(1);
    }
    _loadClassField(internalClassName, fieldName, type, isStatic);
    if (!isStatic) {
      popType();
    }
    pushType(type);
  }

  private void _loadClassField(String internalClassName, String fieldName, JactlType type, boolean isStatic) {
    if (isStatic) {
      mv.visitFieldInsn(GETSTATIC, internalClassName, fieldName, type.descriptor());
    }
    else {
      mv.visitFieldInsn(GETFIELD, internalClassName, fieldName, type.descriptor());
    }
  }

  private void storeClassField(String fieldName, JactlType type, boolean isStatic) {
    storeClassField(classCompiler.internalName, fieldName, type, isStatic);
  }

  private void storeClassField(String internalClassName, String fieldName, JactlType type, boolean isStatic) {
    int stackCount = isStatic ? 1 : 2;
    expect(stackCount);
    _storeClassField(internalClassName, fieldName, type, isStatic);
    popType(stackCount);
  }

  private void _storeClassField(String internalClassName, String fieldName, JactlType type, boolean isStatic) {
    if (isStatic) {
      mv.visitFieldInsn(PUTSTATIC, internalClassName, fieldName, type.descriptor());
    }
    else {
      mv.visitFieldInsn(PUTFIELD, internalClassName, fieldName, type.descriptor());
    }
  }

  private void refreshAliases() {
    // If we are a script (not a class) and then check which globals are mutated by the
    // script and only refresh ones that potentially have been mutated
    if (globalAliases() && classCompiler.classDecl.isScriptClass()) {
      methodFunDecl.globals.forEach((name, varDecl) -> {
        if (classCompiler.classDecl.mutatedGlobals.contains(name)) {
          createAlias(name, varDecl, false);
        }
      });
    }
  }

  private void refreshAllAliases() {
    if (globalAliases()) {
      methodFunDecl.globals.forEach((name, varDecl) -> {
        createAlias(name, varDecl, false);
      });
    }
  }

  private void createAliases(boolean create) {
    if (globalAliases()) {
      methodFunDecl.globals.forEach((name, varDecl) -> {
        createAlias(name, varDecl, create);
      });
    }
  }

  private void undefineAliases() {
    Label end = new Label();
    mv.visitLabel(end);
    if (globalAliases()) {
      methodFunDecl.globals.forEach((name, varDecl) -> {
        Integer slot = globalSlots.get(name);
        mv.visitLocalVariable(name, varDecl.type.descriptor(), null, globalsLabel, end, slot);
        stack.freeSlot(slot);
      });
    }
  }

  /**
   * Create or refresh local alias for a global variable and store the value in the local
   * @param varName  variable name
   * @param varDecl  Expr.VarDecl
   */
  private void createAlias(String varName, Expr.VarDecl varDecl, boolean create) {
    if (create) {
      int slot = stack.allocateGlobalVarSlot(varName, varDecl.type.unboxed());
      globalSlots.put(varDecl.name.getStringValue(), slot);
    }
    int slot = stack.globalVarSlot(varName);
    loadGlobals();
    loadConst(varName);
    MethodRef method = RuntimeUtils.getGlobalVarMethod(varDecl.type);
    loadConst(classCompiler.context.allowUndeclaredGlobals);
    loadLocation(varDecl.location);
    if (method == null) {
      invokeMethod(RuntimeUtils.GET_GLOBAL_OTHER);
      if (create && !varDecl.type.is(ANY)) {
        if (varDecl.type.isHostClass()) {
          // Need to make sure that if object is a subclass that it is allowed
          dupVal();
          loadLocation(varDecl.location);
          invokeMethod(RuntimeUtils.CHECK_HOST_CLASS);
        }
        tryCatch(ClassCastException.class, false,
                 () -> Utils.checkCast(mv, varDecl.type),
                 () -> throwError("Global variable " + varName + " not of type " + varDecl.type.toString(), methodFunDecl.location));
      }
      else {
        Utils.checkCast(mv, varDecl.type);
      }
      popType();
      pushType(varDecl.type);
    }
    else {
      invokeMethod(method);
    }
    unbox(varDecl);
    storeLocal(slot);
  }

  /**
   * Load variable from slot or globals or HeapLocal as required.
   */
  void loadVar(Expr.VarDecl varDecl) {
    String varName = varDecl.name.getStringValue();
    if (varDecl.isGlobal) {
      int slot = -1;
      if (globalAliases()) {
        slot = stack.globalVarSlot(varName);
        loadLocal(slot);
        return;
      }
      loadGlobals();
      loadConst(varName);
      MethodRef method = RuntimeUtils.getGlobalVarMethod(varDecl.type);
      loadConst(classCompiler.context.allowUndeclaredGlobals);
      loadLocation(varDecl.location);
      if (method == null) {
        invokeMethod(RuntimeUtils.GET_GLOBAL_OTHER);
        checkCast(varDecl.type);
      }
      else {
        invokeMethod(method);
      }
      if (varDecl.type.isHostClass()) {
        // Need to make sure that if object is a subclass that it is allowed
        dupVal();
        loadLocation(varDecl.location);
        invokeMethod(RuntimeUtils.CHECK_HOST_CLASS);
      }
      //unbox(varDecl);
      if (slot != -1) {
        storeLocal(slot);
        loadLocal(slot);
      }
      return;
    }

    if (varDecl.slot < 0 && varDecl.isField) {
      if (varDecl.funDecl == null) {
        // Actual field
        loadLocal(0);
        loadClassField(classCompiler.internalName, varName, varDecl.type, false);
      }
      else {
        // Method
        loadBoundMethodHandle(varDecl.funDecl);
      }
      return;
    }

    // Check to see if we should load the value from a HeapLocal rather than directly from
    // the local slot.
    // If we are in normal method and we are a HeapLocal then get the right type out of
    // the HeapLocal.
    // If we are in the wrapper method and we are an explicit param that has not been marked
    // as being isWrapperHeapLocal (because it won't get promoted to HeapLocal until actual
    // method) then treat like a normal local not a HeapLocal.
    if (varDecl.isHeapLocal) {
      loadLocal(varDecl.slot);
      MethodRef method;
      if (varDecl.type.isBoxed()) {
        invokeMethod(HeapLocal.GET_VALUE_METHOD);
        checkCast(varDecl.type);
        return;
      }
      else {
        switch (varDecl.type.getType()) {
          case BYTE:         method = HeapLocal.BYTE_VALUE_METHOD;         break;
          case INT:          method = HeapLocal.INT_VALUE_METHOD;          break;
          case LONG:         method = HeapLocal.LONG_VALUE_METHOD;         break;
          case DOUBLE:       method = HeapLocal.DOUBLE_VALUE_METHOD;       break;
          case DECIMAL:      method = HeapLocal.DECIMAL_VALUE_METHOD;      break;
          case STRING:       method = HeapLocal.STRING_VALUE_METHOD;       break;
          case MATCHER:      method = HeapLocal.MATCHER_VALUE_METHOD;      break;
          default:           method = HeapLocal.GET_VALUE_METHOD;          break;
        }
        invokeMethod(method);
        if (varDecl.type.is(BYTE)) {
          _loadConst(255);
          mv.visitInsn(IAND);
        }
        if (varDecl.type.is(INSTANCE,ARRAY,MAP,LIST)) {
          checkCast(varDecl.type);
        }
        return;
      }
    }

    // Otherwise just load the value from the locals slot
    loadLocal(varDecl.slot);
  }

  /**
   * Make sure type on stack matches expected type.
   * (If we know at compile time we have the right type then we don't need to do a CHECKCAST).
   * @param type the type to check against
   */
  void checkCast(JactlType type) {
    expect(1);
    if (peek().equals(type)) {
      return;
    }
    Utils.checkCast(mv, type.boxed());
    popType();
    pushType(type.boxed());
  }

  /**
   * Store value on stack into variable
   * @param expr  Identifier or VarDecl
   */
  void storeVar(Expr expr) {
    Expr.VarDecl varDecl = expr instanceof Expr.VarDecl ? (Expr.VarDecl)expr : null;
    if (varDecl == null) {
      if (!(expr instanceof Expr.Identifier)) {
        throw new IllegalStateException("Internal error: unexpected type " + expr.getClass());
      }
      varDecl = ((Expr.Identifier)expr).varDecl;
    }
    storeVar(varDecl);
  }

  /**
   * Store value from stack into given variable (local, global, field, HeapLocal)
   * Expect stack:  ..., value
   */
  private void storeVar(Expr.VarDecl varDecl) {
    expect(1);
    String varName = varDecl.name.getStringValue();
    if (varDecl.isGlobal) {
      if (globalAliases()) {
        int slot = stack.globalVarSlot(varName);
        unboxIfNeeded();
        storeLocal(slot);
        loadLocal(slot);
      }
      box();
      loadGlobals();
      swap();
      loadConst(varName);
      swap();
      invokeMethod(MAP_PUT_METHOD);
      // Pop result of put since we are not interested in previous value
      popVal();
      return;
    }

    if (varDecl.slot < 0 && varDecl.isField) {
      loadLocal(0);  // "this"
      swap();
      storeClassField(varDecl.name.getStringValue(), varDecl.type, false);
      return;
    }

    if (varDecl.isHeapLocal) {
      box();
      loadLocal(varDecl.slot);
      swap();
      invokeMethod(HeapLocal.SET_VALUE_METHOD);
      return;
    }

    // Otherwise normal local var
    if (varDecl.type.isBoxed()) {
      box();
    }
    else if (peek().isBoxed()) {
      unboxAlways();
    }
    storeLocal(varDecl.slot);
  }

  void storeLocal(int slot) {
    stack.storeLocal(slot);
  }

  void _storeLocal(int slot) {
    stack._storeLocal(slot);
  }

  /**
   * Load field value from a map or list or instance.
   * Stack is expected to have: ..., parent, field
   * A default value can be supplied which will be used if field does not exist. This is used for the
   * special case of RuntimeUtils.DEFAULT_VALUE which is a value that means use whatever sensible
   * default makes sense in the context.
   * E.g. if doing integer arithmetic use 0 or if doing string concatenation use ''.
   * @param exprType        the expected type of the result
   * @param accessOperator  the type of field access ('.', '?.', '[', '?[')
   * @param defaultValue    use this as the default value
   * @param location        location in the code
   */
  private void loadField(JactlType exprType, Token accessOperator, Object defaultValue, Location location) {
    expect(2);
    box();                        // Field name/index passed as Object
    if (defaultValue != null) {
      loadConst(accessOperator.is(DOT, QUESTION_DOT));
      loadConst(accessOperator.is(QUESTION_DOT, QUESTION_SQUARE));
      // Special case for RuntimeUtils.DEFAULT_VALUE
      if (defaultValue == RuntimeUtils.DEFAULT_VALUE) {
        mv.visitFieldInsn(GETSTATIC, Utils.RUNTIME_UTILS_INTERNAL, "DEFAULT_VALUE", "Ljava/lang/Object;");
        pushType(ANY);
      }
      else {
        loadConst(defaultValue);
      }
      box();
      loadConst(!insideTryCatchNullError());
      loadLocation(location);
      invokeMethod(RuntimeUtils.LOAD_FIELD_OR_DEFAULT_METHOD);
    }
    else {
      if (peek2().is(MAP)) {
        loadConst(accessOperator.is(QUESTION_DOT, DOT));
        loadConst(accessOperator.is(QUESTION_DOT, QUESTION_SQUARE));
        loadConst(!insideTryCatchNullError());
        loadLocation(location);
        invokeMethod(RuntimeUtils.LOAD_MAP_FIELD_METHOD);
      }
      else {
        loadConst(accessOperator.is(DOT, QUESTION_DOT));
        loadConst(accessOperator.is(QUESTION_DOT, QUESTION_SQUARE));
        loadConst(!insideTryCatchNullError());
        loadLocation(location);
        invokeMethod(RuntimeUtils.LOAD_FIELD_METHOD);
      }
    }
  }

  /**
   * Expect to have on stack: ... parent,field
   */
  private void loadMethodOrField(Token accessOperator) {
    expect(2);
    box();                        // Field name/index passed as Object
    loadConst(accessOperator.is(DOT, QUESTION_DOT));
    loadConst(accessOperator.is(QUESTION_DOT, QUESTION_SQUARE));
    loadConst(!insideTryCatchNullError());
    loadLocation(accessOperator);
    invokeMethod(RuntimeUtils.LOAD_FIELD_METHOD);
  }

  /**
   * Expect on stack: ...,parent,field
   */
  private void loadOrCreateField(Token accessOperator, JactlType defaultType, Location location) {
    expect(2);
    box();                        // Field name/index passed as Object
    loadConst(accessOperator.is(DOT, QUESTION_DOT));
    loadConst(accessOperator.is(QUESTION_DOT, QUESTION_SQUARE));
    if (defaultType.is(ANY)) {
      defaultType = accessOperator.is(DOT,QUESTION_DOT) ? MAP : LIST;
    }
    assert defaultType.is(MAP, LIST) : "Type must be MAP/LIST when createIfMissing set (not " + defaultType + ")";
    loadConst(defaultType.is(MAP));
    loadConst(!insideTryCatchNullError());
    loadLocation(location);
    invokeMethod(RuntimeUtils.LOAD_OR_CREATE_FIELD_METHOD);
  }

  /**
   * Expect on stack: parent
   */
  private void loadOrCreateInstanceField(Expr.Binary expr) {
    boolean isMap = !expr.type.is(LIST);

    int parentVar = stack.saveInTemp();
    loadLocal(parentVar);
    compile(expr.right);
    expect(2);
    box();                        // Field name/index passed as Object
    loadConst(!insideTryCatchNullError());
    loadLocation(expr.right.location);
    invokeMethod(RuntimeUtils.GET_FIELD_GETTER_METHOD);
    setStackType(JactlType.createInstanceType(Field.class));
    dupVal();
    int fieldVar = stack.saveInTemp();
    loadLocal(parentVar);
    invokeMethod(FIELD_GET_METHOD);
    // If value is non-null then nothing else to do
    dupVal();
    Label end = new Label();
    mv.visitJumpInsn(IFNONNULL, end);
    popType();
    popVal();

    // We have no value for the field so we have to construct a default value. Type of field must be Map/List or
    // Instance for us to be doing auto-creation.
    boolean async = asyncAutoCreateAllowed();
    emitIf(async, IfTest.IS_TRUE,
           () -> {
             loadLocal(fieldVar);
             invokeMethod(FIELD_GET_TYPE_METHOD);
             dupVal();
             loadConst(JactlObject.class);
             swap();
             invokeMethod(CLASS_IS_ASSIGNABLE_FROM_METHOD);
           },
           () -> {
             // Construct new object
             loadConst(null);
             invokeMethod(CLASS_GET_CONSTRUCTOR_METHOD);
             loadConst(null);
             invokeMethod(CONSTRUCTOR_NEW_INSTANCE_METHOD);
             invokeMaybeAsync(async, ANY, 1, expr.right.location,
                              () -> {
                                loadNullContinuation();
                                loadLocation(expr.right.location);
                                loadConst(null);
                              },
                              () -> {
                                if (!async) {
                                  // Detect attempt at suspending if we are not supposed to be async
                                  Label blockStart = new Label();
                                  Label blockEnd   = new Label();
                                  Label catchLabel = new Label();
                                  Label afterCatch = new Label();
                                  mv.visitTryCatchBlock(blockStart, blockEnd, catchLabel, Utils.CONTINUATION_INTERNAL);
                                  mv.visitLabel(blockStart);
                                  invokeMethod(Utils.JACTL_INIT_WRAPPER_METHOD);
                                  mv.visitJumpInsn(GOTO, afterCatch);
                                  mv.visitLabel(blockEnd);
                                  mv.visitLabel(catchLabel);
                                  throwError("Detected async function invocation during instance auto-creation (which is not allowed)", expr.right.location);
                                  mv.visitLabel(afterCatch);
                                }
                                else {
                                  invokeMethod(Utils.JACTL_INIT_WRAPPER_METHOD);
                                }
                              });
           },
           () -> {
             popVal();     // Don't need the field class
             loadConst(isMap ? MAP : LIST);
             loadLocation(expr.right.location);
             invokeMethod(RuntimeUtils.DEFAULT_VALUE_METHOD);
           });

    mv.visitLabel(end);        // :end
    dupVal();
    loadLocal(fieldVar);
    swap();
    loadLocal(parentVar);
    swap();
    tryCatch(IllegalArgumentException.class,
             true, () -> invokeMethod(FIELD_SET_METHOD),
             () -> {
               popVal();
               throwError("Cannot set field to " + (isMap ? "Map" : "List") + ": field type incomptible", expr.right.location);
               popType(3);  // Pop types for field, parent, value
             });

    stack.freeSlot(parentVar);
    stack.freeSlot(fieldVar);
  }

  private boolean asyncAutoCreateAllowed() {
    return classCompiler.context.autoCreateAsync();
  }

  private void loadDefaultValueOrNewInstance(JactlType type, Token location) {
    if (type.is(INSTANCE)) {
      // If there is no no-arg constructor (i.expr. there is at least one mandatory field) then we have to throw
      // a NullError since field is currently null
      JactlClassDescriptor classDesc = type.getJactlClassDescriptor();
      FunctionDescriptor   initMethod           = classDesc.getInitMethod();
      if (initMethod.paramCount > 0) {
        throwNullError("Null value during field access - Cannot auto-create: type " + classDesc.getPrettyName() + " has mandatory field(s) " + String.join(", ", classDesc.getAllMandatoryFields().keySet()), location);
        pushType(type);
      }
      else {
        if (asyncAutoCreateAllowed()) {
          invokeMaybeAsync(initMethod.isAsync(), type, 0, location,
                           () -> {
                             newInstance(type);
                             if (initMethod.isAsync()) {
                               loadNullContinuation();
                             }
                             if (initMethod.needsLocation) {
                               loadLocation(location);
                             }
                           },
                           () -> {
                             invokeMethod(initMethod, false);
                           });
        }
        else {
          newInstance(type);
          loadLocation(location);
          invokeMethod(false, false, type.getClassDescriptor().getInternalName(), Utils.JACTL_INIT_NOASYNC, type, Utils.listOf(STRING, INT), getMethodDescriptor(type, Utils.listOf(STRING,INT)));
        }
      }
      return;
    }

    // Other types we fall back to default value
    loadDefaultValue(type);
  }

  /**
   * Compile an index for given parent. If we know the size of the parent and
   * we have a constant number as the index we can avoid some runtime checks.
   * @param   parent   the parent
   * @param   index    the index
   * @return true if we had a constant numerical index and index is in range
   */
  private boolean compileIndex(Expr parent, Expr index) {
    JactlType parentType = parent.type;
    
    // If we have a "final" array and we know the size of its initialiser then we know
    // the size of the array so we can avoid having to do runtime checks if we also
    // know that the value of the index at compile time
    if (index.isConst && index.constValue instanceof Number && parent instanceof Expr.Identifier && parentType.is(ARRAY)) {
      Expr.Identifier ident = (Expr.Identifier) parent;
      if (ident.varDecl.isEffectivelyFinal) {
        int length = length(ident.varDecl.initialiser);
        if (length >= 0) {
          int idx = RuntimeUtils.arrayIndex(index.constValue, index.location);
          int originalIdx = idx;
          if (idx < 0) {
            idx = idx + length;
          }
          if (idx < 0 || idx >= length) {
            error("Array index out of bounds: index " + originalIdx + " not in range for array of size " + length, index.location);
            return false;
          }
          expect(1);
          loadConst(idx);
          return true;
        }
      }
    }

    compile(index);
    return false;
  }
  
  /**
   * Load array element or string char
   * <p>Expect on stack: ...,parent,index
   * @param parent the parent expr
   * @param index  the index
   * @param simpleIndex true if index is a range checked constant number
   */
  private void loadArrElemOrStringChar(Expr parent, Expr index, boolean simpleIndex) {
    JactlType parentType = parent.type;
    expect(2);
    if (!peek().is(INT)) {
      box();
      loadLocation(index.location);
      invokeMethod(RuntimeUtils.ARRAY_INDEX_METHOD);
    }

    if (simpleIndex) {
      unsafeLoadElem(parentType, null);
      return;
    }
    
    // Check for negative value (offset from length) unless we have a constant value that is already >= 0
    if (!index.isConst || !(index.constValue instanceof Number) || ((Number) index.constValue).intValue() < 0) {
      Label NOT_NEGATIVE = new Label();
      _dupVal();
      mv.visitJumpInsn(IFGE, NOT_NEGATIVE);
      mv.visitInsn(SWAP);
      mv.visitInsn(DUP_X1);
      emitLength(parentType, parent.location);
      mv.visitInsn(IADD);
      mv.visitLabel(NOT_NEGATIVE);     // :NOT_NEGATIVE
    }

    tryCatch(IndexOutOfBoundsException.class, false,
             () -> {
               unsafeLoadElem(parentType, null);
             },
             () -> {
               invokeMethod(THROWABLE_GET_MESSAGE_METHOD);
               _throwErrorWithString("Index out of bounds: ", index.location);
             });
  }

  private int length(Expr expr) {
    if (expr instanceof Expr.Identifier) {
      Expr.VarDecl varDecl = ((Expr.Identifier) expr).varDecl;
      if (varDecl.isEffectivelyFinal) {
        expr = varDecl.initialiser;
      }
    }
    if (expr instanceof Expr.InvokeNew) {
      Expr dim1 = ((Expr.InvokeNew) expr).dimensions.get(0);
      if (dim1.isConst && dim1.constValue instanceof Number) {
        return ((Number)dim1.constValue).intValue();
      }
    }
    else if (expr instanceof Expr.ListLiteral) {
      return ((Expr.ListLiteral) expr).exprs.size();
    }
    return -1;
  }
  
  void emitLength(Token location) {
    emitLength(peek(), location);
  }

  private void emitLength(JactlType parentType, Token location) {
    expect(1);
    if (parentType.is(STRING)) {
      invokeMethod(STRING_LENGTH_METHOD);
    }
    else if (parentType.is(LIST)) {
      invokeMethod(LIST_SIZE_METHOD);
    }
    else if (parentType.is(MAP)) {
      invokeMethod(MAP_SIZE_METHOD);
    }
    else if (parentType.is(ARRAY)) {
      popType();
      mv.visitInsn(ARRAYLENGTH);
      pushType(INT);
    }
    else if (parentType.is(ANY)) {
      loadLocation(location);
      invokeMethod(RuntimeUtils.LENGTH_METHOD);
    }
    else {
      throw new IllegalStateException("Internal error: unexpected type " + parentType);
    }
  }

  /**
   * Load list/array element or string char at given position.
   * Does not check for length first.
   * Expect on stack:  ...,parent,index
   */
  void unsafeLoadElem(JactlType parentType, Token location) {
    expect(2);
    if (parentType.is(STRING)) {
      invokeMethod(STRING_CHAR_AT_METHOD);
      invokeMethod(STRING_VALUE_OF_METHOD);
    }
    else if (parentType.is(ARRAY)) {
      popType(2);
      loadArrayElem(parentType);
    }
    else if (parentType.is(LIST)) {
      invokeMethod(LIST_GET_METHOD);
    }
    else if (parentType.is(ANY)) {
      loadLocation(location);
      invokeMethod(RuntimeUtils.LOAD_ARRAY_FIELD_INT_METHOD);
    }
    else {
      throw new IllegalStateException("Internal error: unexpected type " + parentType);
    }
  }

  private void loadArrayElem(JactlType parentType) {
    Utils.loadArrayElement(mv, parentType.getArrayElemType(), classCompiler.context);
    pushType(parentType.getArrayElemType());
  }

  /**
   * Store value into given index of an array
   * <p>Expect to have on stack: ... value</p>
   * <p>Leaves original value on stack</p>
   */
  private void storeArrayValue(Expr.FieldAssign expr) {
    if (!expr.accessType.is(QUESTION_SQUARE, LEFT_SQUARE)) {
      error("Field access not supported for Array object", expr.accessType);
    }
    JactlType arrayType = expr.parent.type.getArrayElemType();
    dupVal();         // save original result if needed
    convertTo(arrayType, expr.expr, true, expr.expr.location);
    compile(expr.parent);
    if (couldBeNull(expr.parent) && expr.accessType.is(QUESTION_SQUARE)) {
      emitIf(expr.field.isAsync, IfTest.IS_NOTNULL,
             () -> dupVal(),
             () -> { _storeArrayValue(expr); box(); },
             () -> { popVal(3); loadNull(expr.type.boxed()); });
    }
    else {
      if (couldBeNull(expr.parent)) {
        throwIfNull("Null value for array", expr.parent.location);
      }
      _storeArrayValue(expr);
    }
  }
  
  private void _storeArrayValue(Expr.FieldAssign expr) {
    int parentVar = stack.allocateSlot(expr.parent.type);
    storeLocal(parentVar);
    if (expr.field instanceof Expr.Literal && expr.field.type.isNumeric()) {
      Number value = (Number)((Expr.Literal) expr.field).value.getValue();
      int index = RuntimeUtils.arrayIndex(value, expr.field.location);
      int parentLength = length(expr.parent);
      if (parentLength >= 0) {
        if (index < 0) {
          // Index is from end of array
          index += parentLength;
        }
        if (index < 0 || index >= parentLength) {
          error("Array index out of bounds: index " + index + " not in range for array of size " + parentLength, expr.field.location);
          return;
        }
        else {
          loadLocal(parentVar);
          swap();
          loadConst(index);
          swap();
          Utils.storeArrayElement(mv, peek());
          popType(3);
        }
      }
      else {
        int finalIndex = index;
        tryCatch(ArrayIndexOutOfBoundsException.class, false,
                 () -> {
                   loadLocal(parentVar);
                   swap();
                   loadConst(finalIndex);
                   if (finalIndex < 0) {
                     _loadLocal(parentVar);
                     mv.visitInsn(ARRAYLENGTH);
                     mv.visitInsn(IADD);
                   }
                   swap();
                   Utils.storeArrayElement(mv, peek());
                   popType(3);
                 },
                 () -> {
                   loadConst(finalIndex);
                   _throwErrorWithInt("Array index out of bounds: ", expr.field.location);
                 });
      }
    }
    else {
      compile(expr.field);
      if (!expr.field.type.is(INT)) {
        box();
        loadLocation(expr.field.location);
        invokeMethod(RuntimeUtils.ARRAY_INDEX_METHOD);
      }
      unbox(expr.field);
      _dupVal();
      Label NOT_NEGATIVE = new Label();
      mv.visitJumpInsn(IFGE, NOT_NEGATIVE);
      _loadLocal(parentVar);
      mv.visitInsn(ARRAYLENGTH);
      mv.visitInsn(IADD);
NOT_NEGATIVE: mv.visitLabel(NOT_NEGATIVE);
      tryCatch(ArrayIndexOutOfBoundsException.class, false,
               () -> {
                 // Have value,index on stack
                 swap();
                 int valueSlot = stack.allocateSlot(peek());
                 storeLocal(valueSlot);
                 loadLocal(parentVar);
                 swap();
                 loadLocal(valueSlot);
                 Utils.storeArrayElement(mv, peek());
                 popType(3);
                 stack.freeSlot(valueSlot);
               },
               () -> {
                 invokeMethod(THROWABLE_GET_MESSAGE_METHOD);
                 _throwErrorWithString("Array index out of bounds: ", expr.field.location);
               });
    }
    stack.freeSlot(parentVar);
  }

  /**
   * Expect to have on stack: ..., value, parent, field
   */
  private void storeValueParentField(Token accessOperator, Token fieldLocation, Token valueLocation) {
    expect(3);
    if (peek2().is(MAP)) {
      loadConst(!insideTryCatchNullError());
      loadLocation(fieldLocation);
      invokeMethod(RuntimeUtils.STORE_MAP_FIELD_METHOD);
    }
    else {
      loadConst(accessOperator.is(DOT, QUESTION_DOT));
      loadConst(!insideTryCatchNullError());
      loadLocation(fieldLocation);
      loadLocation(valueLocation);
      invokeMethod(RuntimeUtils.STORE_VALUE_PARENT_FIELD_METHOD);
    }
  }

  /**
   * Expect to have on stack: ..., parent, field, value
   * @param accessOperator        type of field access ('.' or '?.')
   * @param shouldReturnFieldType true if return value should be value we stored in field after conversion.
   *                              false if original value should be returned.
   *                              When using ++/-- the type of the expression is the field type not the value type
   *                              so we set this to true for ++/-- and false for other types like +=, -=, etc.
   */
  private void storeParentFieldValue(Token accessOperator, boolean shouldReturnFieldType) {
    expect(3);
    box();
    loadConst(accessOperator.is(DOT, QUESTION_DOT));
    loadConst(shouldReturnFieldType);
    loadConst(!insideTryCatchNullError());
    loadLocation(accessOperator);
    invokeMethod(RuntimeUtils.STORE_PARENT_FIELD_VALUE_METHOD);
  }

  Void loadLocal(int slot) {
    stack.loadLocal(slot);
    return null;
  }

  void _loadLocal(int slot) {
    stack._loadLocal(slot);
  }

  void loadLocation(SourceLocation location) {
    _loadLocation(location);
    pushType(STRING);
    pushType(INT);
  }

  void _loadLocation(SourceLocation sourceLocation) {
    if (sourceLocation instanceof LocalLocation) {
      LocalLocation localLocation = (LocalLocation) sourceLocation;
      _loadLocal(localLocation.sourceSlot);
      _loadLocal(localLocation.offsetSlot);
      return;
    }
    if (sourceLocation instanceof Location) {
      Location location = (Location) sourceLocation;
      _loadConst(location.getSource());
      _loadConst(location.getOffset());
      return;
    }
    throw new IllegalStateException("Unexpected SourceLocation type " + sourceLocation.getClass().getName());
  }

  private static class TryCatch {
    Class catchClass;
    Label tryBlockEnd;
    Label catchBlock;

    TryCatch(Class catchClass, Label tryBlockEnd, Label catchBlock) {
      this.catchClass = catchClass;
      this.tryBlockEnd = tryBlockEnd;
      this.catchBlock = catchBlock;
    }
  }

  private void error(String msg, Location location) {
    throw new CompileError(msg, location);
  }
}
