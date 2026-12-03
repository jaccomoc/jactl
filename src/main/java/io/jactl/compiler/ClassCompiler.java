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
import io.jactl.runtime.*;
import org.objectweb.asm.*;
import org.objectweb.asm.util.Textifier;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static io.jactl.JactlType.*;
import static io.jactl.JactlType.DOUBLE;
import static io.jactl.JactlType.LONG;
import static io.jactl.Utils.*;
import static org.objectweb.asm.Opcodes.*;

public class ClassCompiler {

  final JactlContext             context;
  final String                   internalName;
  final String                   source;
  final String                   pkg;
  final String                   className;
  final Stmt.ClassDecl           classDecl;
  final String                   sourceName;      // Name of source file
  protected String               internalBaseName;
  protected ClassVisitor         cv;
  protected JactlClassWriter     cw;
  protected MethodVisitor        constructor;
  protected MethodVisitor        classInit;   // MethodVisitor for static class initialiser
  protected JactlClassDescriptor classDescriptor;
  protected Class                compiledClass;
  protected Textifier            printer;
  protected int                  printSize = 0;
  protected Type                 classType;

  final         Map<Object,String> classConstantNames = new HashMap<>();
  private       int                classConstantCnt   = 0;

  private static final String CONTINUATION_METHOD_DESCRIPTOR = Type.getMethodDescriptor(Type.getType(Object.class), Type.getType(Continuation.class));

  public ClassCompiler(String source, JactlContext context, String jactlPkg, Stmt.ClassDecl classDecl, String sourceName) {
    this.context         = context;
    this.pkg             = jactlPkg;
    this.className       = classDecl.name.getStringValue();
    this.classDecl       = classDecl;
    this.classDescriptor = classDecl.classDescriptor;
    internalName         = classDescriptor.getInternalName();
    this.classType       = Type.getType("L" + internalName + ";");
    this.source          = source;
    this.sourceName      = sourceName;
    internalBaseName = classDecl.baseClass != null ? classDecl.baseClass.getInternalName() : null;
    if (classDecl.isScriptClass()) {
      internalBaseName = Utils.JACTL_SCRIPT_OBJECT_INTERNAL;
    }
    String superName = internalBaseName == null ? Utils.OBJECT_INTERNAL : internalBaseName;

    cw = new JactlClassWriter(context, internalName, superName);
    cv = cw.getClassVisitor();

    cv.visit(Utils.JAVA_VERSION, ACC_PUBLIC, internalName, null, superName, new String[] {Utils.JACTL_OBJECT_INTERNAL });
    cv.visitSource(sourceName, null);

    classInit = cv.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
    classInit.visitCode();

    // Default constructor
    constructor = cv.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null);
    constructor.visitCode();
    constructor.visitVarInsn(ALOAD, 0);
    constructor.visitMethodInsn(INVOKESPECIAL, superName, "<init>", "()V", false);

    FieldVisitor fieldVisitor = cv.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL | ACC_SYNTHETIC, Utils.JACTL_FIELDS_METHODS_MAP, MAP.descriptor(), null, null);
    fieldVisitor.visitEnd();
    classInit.visitTypeInsn(NEW, Utils.JACTL_MAP_INTERNAL);
    classInit.visitInsn(DUP);
    classInit.visitMethodInsn(INVOKESPECIAL, Utils.JACTL_MAP_INTERNAL, "<init>", "()V", false);
    classInit.visitFieldInsn(PUTSTATIC, internalName, Utils.JACTL_FIELDS_METHODS_MAP, "Ljava/util/Map;");
    fieldVisitor = cv.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL | ACC_SYNTHETIC, Utils.JACTL_STATIC_FIELDS_METHODS_MAP, MAP.descriptor(), null, null);
    fieldVisitor.visitEnd();
    classInit.visitTypeInsn(NEW, Utils.JACTL_MAP_INTERNAL);
    classInit.visitInsn(DUP);
    classInit.visitMethodInsn(INVOKESPECIAL, Utils.JACTL_MAP_INTERNAL, "<init>", "()V", false);
    classInit.visitFieldInsn(PUTSTATIC, internalName, Utils.JACTL_STATIC_FIELDS_METHODS_MAP, "Ljava/util/Map;");
    fieldVisitor = cv.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL | ACC_SYNTHETIC, Utils.JACTL_PRETTY_NAME_FIELD, Utils.STRING_TYPE_DESCRIPTOR, null, null);
    fieldVisitor.visitEnd();
    classInit.visitLdcInsn(classDescriptor.getPrettyName());
    classInit.visitFieldInsn(PUTSTATIC, internalName, Utils.JACTL_PRETTY_NAME_FIELD, Utils.STRING_TYPE_DESCRIPTOR);

    // Add instance method and static for retrieving map of static Jactl fields and methods
    MethodVisitor mv = cv.visitMethod(ACC_PUBLIC, Utils.JACTL_STATIC_FIELDS_METHODS_GETTER,
                                      "()Ljava/util/Map;", null, null);
    mv.visitCode();
    mv.visitFieldInsn(GETSTATIC, internalName, Utils.JACTL_STATIC_FIELDS_METHODS_MAP, "Ljava/util/Map;");
    mv.visitInsn(ARETURN);
    mv.visitMaxs(0, 0);
    mv.visitEnd();
    mv = cv.visitMethod(ACC_PUBLIC | ACC_STATIC | ACC_FINAL, Utils.JACTL_STATIC_FIELDS_METHODS_STATIC_GETTER,
                                      "()Ljava/util/Map;", null, null);
    mv.visitCode();
    mv.visitFieldInsn(GETSTATIC, internalName, Utils.JACTL_STATIC_FIELDS_METHODS_MAP, "Ljava/util/Map;");
    mv.visitInsn(ARETURN);
    mv.visitMaxs(0, 0);
    mv.visitEnd();

    // Add method for retrieving map of fields and methods
    mv = cv.visitMethod(ACC_PUBLIC, Utils.JACTL_FIELDS_METHODS_GETTER,
                        "()Ljava/util/Map;", null, null);
    mv.visitCode();
    mv.visitFieldInsn(GETSTATIC, internalName, Utils.JACTL_FIELDS_METHODS_MAP, "Ljava/util/Map;");
    mv.visitInsn(ARETURN);
    mv.visitMaxs(0, 0);
    mv.visitEnd();

    if (classDecl.baseClass != null) {
      // Add all fields/methods from parent class to this one
      classInit.visitFieldInsn(GETSTATIC, internalName, Utils.JACTL_STATIC_FIELDS_METHODS_MAP, MAP.descriptor());
      classInit.visitFieldInsn(GETSTATIC, classDecl.baseClass.getInternalName(), Utils.JACTL_STATIC_FIELDS_METHODS_MAP, MAP.descriptor());
      classInit.visitMethodInsn(INVOKEINTERFACE, "java/util/Map", "putAll", "(Ljava/util/Map;)V", true);
      classInit.visitFieldInsn(GETSTATIC, internalName, Utils.JACTL_FIELDS_METHODS_MAP, MAP.descriptor());
      classInit.visitFieldInsn(GETSTATIC, classDecl.baseClass.getInternalName(), Utils.JACTL_FIELDS_METHODS_MAP, MAP.descriptor());
      classInit.visitMethodInsn(INVOKEINTERFACE, "java/util/Map", "putAll", "(Ljava/util/Map;)V", true);
    }

    // Create class static fields for all list/map constants
    classDecl.classConstants.forEach(c -> {
      assert c instanceof List || c instanceof Map || c.getClass().isArray();
      String       fieldName  = JACTL_PREFIX + "constant_" + classConstantCnt++;
      String       descriptor = c instanceof List ? LIST.descriptor() : c instanceof Map ? MAP.descriptor() : Type.getDescriptor(c.getClass());
      FieldVisitor fv         = cv.visitField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL | ACC_SYNTHETIC, fieldName, descriptor, null, null);
      fv.visitEnd();
      loadConstant(c);
      classInit.visitFieldInsn(PUTSTATIC, internalName, fieldName, descriptor);
      classConstantNames.put(c, fieldName);
    });
  }

  protected void printNewTrace() {
    if (printer == null || !debug(3)) {
      return;
    }
    List<String> lines = printer.text.stream()
                                     .flatMap(o -> o instanceof List ? ((List<String>)o).stream() : Stream.of((String)o))
                                     .collect(Collectors.toList());

    if (lines.size() > printSize) {
      lines.stream().skip(printSize).forEach(System.out::print);
    }
    printSize = lines.size();
  }

  public void compileClass() {
    compileSingleClass();
    compileInnerClasses();
  }

  protected void compileSingleClass() {
    classDecl.fieldVars.forEach(this::defineField);
    classDecl.methods.forEach(method -> compileMethod(method.declExpr));
    compileJactlObjectFunctions();
    finishClassCompile();
  }

  protected void compileInnerClasses() {
    List<Stmt.ClassDecl> orderedInnerClasses = allInnerClasses(classDecl).sorted((a, b) -> Integer.compare(ancestorCount(a), ancestorCount(b))).collect(Collectors.toList());
    orderedInnerClasses.forEach(clss -> {
      if (clss != classDecl) {
        ClassCompiler compiler = new ClassCompiler(source, context, pkg, clss, sourceName);
        compiler.compileSingleClass();
      }
    });
  }
  
  protected boolean globalsHaveErasedType() {
    return false;
  }

  private Stream<Stmt.ClassDecl> allInnerClasses(Stmt.ClassDecl classDecl) {
    return Stream.concat(Stream.of(classDecl), classDecl.innerClasses.stream().flatMap(this::allInnerClasses));
  }

  private int ancestorCount(Stmt.ClassDecl classDecl) {
    int count = 0;
    for (ClassDescriptor baseClass = classDecl.classDescriptor.getBaseClass(); baseClass != null; baseClass = baseClass.getBaseClass()) {
      count++;
    }
    return count;
  }

  void finishClassCompile() {
    constructor.visitInsn(RETURN);
    constructor.visitMaxs(0, 0);
    constructor.visitEnd();

    classInit.visitInsn(RETURN);

    classInit.visitMaxs(0, 0);
    classInit.visitEnd();

    cv.visitEnd();

    byte[]   bytes = cw.toByteArray();
    if (context.printSize) {
      System.out.println("Class " + className + ": compiled size = " + bytes.length);
    }
    compiledClass = context.defineClass(globalsHaveErasedType() ? source : null, classDescriptor, bytes);
  }

  /**
   * Create static handle to point to varargs wrapper method and another one for
   * the continuation handle if needed.
   * @param funDecl  the Expr.FunDecl for the method
   */
  protected void addHandleToClass(Expr.FunDecl funDecl) {
    // Helper for creating handle to continuation wrapper
    Consumer<Expr.FunDecl> createContinuationHandle = (decl) -> {
      String       continuationMethod = Utils.continuationMethod(decl.functionDescriptor.implementingMethod);
      String       handleName         = Utils.continuationHandle(decl.functionDescriptor.implementingMethod);
      FieldVisitor handleVar          = cv.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL | ACC_SYNTHETIC, handleName, JactlMethodHandle.TYPE_DESCRIPTOR, null, null);
      handleVar.visitEnd();

      // Wrap in a JactlMethodHandle
      classInit.visitLdcInsn(new Handle(decl.isStatic() ? Opcodes.H_INVOKESTATIC : H_INVOKESPECIAL, internalName, continuationMethod, CONTINUATION_METHOD_DESCRIPTOR, false));
      classInit.visitLdcInsn(classType);
      classInit.visitLdcInsn(handleName);
      classInit.visitMethodInsn(INVOKESTATIC, "io/jactl/runtime/JactlMethodHandle", "create", "(Ljava/lang/invoke/MethodHandle;Ljava/lang/Class;Ljava/lang/String;)Lio/jactl/runtime/JactlMethodHandle;", false);

      // Store handle in static field
      classInit.visitFieldInsn(PUTSTATIC, internalName, handleName, JactlMethodHandle.TYPE_DESCRIPTOR);
    };

    if (!funDecl.isScriptMain) {
      // MethodHandle for the actual method
      classInit.visitLdcInsn(new Handle(funDecl.functionDescriptor.isStaticImplementation ? H_INVOKESTATIC : H_INVOKEVIRTUAL, 
                                        internalName,
                                        funDecl.functionDescriptor.implementingMethod,
                                        MethodCompiler.getMethodDescriptor(funDecl),
                                        false));
      Utils.loadConst(classInit, funDecl.functionDescriptor.isAsync(), context);
      Utils.loadConst(classInit, funDecl.functionDescriptor.needsLocation, context);
      
      Expr.FunDecl wrapper = funDecl.wrapper;
      
      // Load an array of booleans corresponding to which of the heapLocals passed to the wrapper
      // we also pass to the underlying function. Sometimes we have heapLocals that are only used
      // in parameter initialisers and don't actually get passed to the function. We need to know
      // which ones we need to pass so that we can work out which of the bound heapLocal values to
      // pass to the function when using InvokeDynamic.
      Utils.loadConst(classInit, wrapper.heapLocals.size(), context);
      classInit.visitIntInsn(NEWARRAY, T_BOOLEAN);
      int idx = 0;
      for (Expr.VarDecl varDecl: wrapper.heapLocals.keySet()) {
        classInit.visitInsn(DUP);
        Utils.loadConst(classInit, idx++, context);
        Utils.loadConst(classInit, funDecl.heapLocals.containsKey(varDecl), context);
        classInit.visitInsn(BASTORE);
      }

      String methodName       = wrapper.functionDescriptor.implementingMethod;
      String staticHandleName = Utils.staticHandleName(methodName);

      // Get all parameter types
      Type[] paramTypeArr = new  Type[wrapper.heapLocals.size() + 1 + wrapper.parameters.size()];
      int i = 0;
      for (i = 0; i < wrapper.heapLocals.size(); i++) {
        paramTypeArr[i] = HEAPLOCAL.descriptorType();
      }
      // Wrapper method always has a Continuation argument even if it doesn't need it since when invoking through
      // a MethodHandle we have no way of knowing whether it needs a Continuation or not
      paramTypeArr[i++] = CONTINUATION.descriptorType();
      for (Stmt.VarDecl p: wrapper.parameters) {
        paramTypeArr[i++] = p.declExpr.type.descriptorType();
      }
      
      // Wrap in a JactlMethodHandle
      String descriptor = Type.getMethodDescriptor(Utils.OBJECT_TYPE, paramTypeArr);
      classInit.visitLdcInsn(new Handle(wrapper.isStatic() ? Opcodes.H_INVOKESTATIC : H_INVOKEVIRTUAL, internalName, methodName, descriptor, false));
      classInit.visitLdcInsn(classType);
      classInit.visitLdcInsn(staticHandleName);
      classInit.visitMethodInsn(INVOKESTATIC, "io/jactl/runtime/JactlMethodHandle", "create", "(Ljava/lang/invoke/MethodHandle;ZZ[ZLjava/lang/invoke/MethodHandle;Ljava/lang/Class;Ljava/lang/String;)Lio/jactl/runtime/JactlMethodHandle;", false);

      if (!funDecl.isClosure()) {
        classInit.visitInsn(DUP);   // For actual functions/methods we will also store in a map so duplicate first
      }

      // Store in static field
      classInit.visitFieldInsn(PUTSTATIC, internalName, staticHandleName, JactlMethodHandle.TYPE_DESCRIPTOR);

      // For methods/functions store in either _$j$FieldsAndMethods or _$j$StaticMethods as appropriate
      if (!funDecl.isClosure()) {
        String mapName = funDecl.isStatic() ? Utils.JACTL_STATIC_FIELDS_METHODS_MAP : Utils.JACTL_FIELDS_METHODS_MAP;
        classInit.visitFieldInsn(GETSTATIC, internalName, mapName, MAP.descriptor());
        classInit.visitInsn(SWAP);
        Utils.loadConst(classInit, funDecl.nameToken.getStringValue(), context);
        classInit.visitInsn(SWAP);
        classInit.visitMethodInsn(INVOKEINTERFACE, "java/util/Map", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", true);
      }

      if (wrapper.functionDescriptor.isAsync()) {
        createContinuationHandle.accept(wrapper);
      }
    }

    if (funDecl.functionDescriptor.isAsync()) {
      createContinuationHandle.accept(funDecl);
    }
  }

  void compileMethod(Expr.FunDecl method) {
    String methodName =  method.functionDescriptor.implementingMethod;
    
    // For script classes we haven't yet added the function descriptor to the class descriptor so
    // do it here so that InvokeDynamicBootstrap can find it when looking for whether default values
    // are needed for missing parameters
    if (classDescriptor.isScriptClass() || method.isClosure()) {
      classDescriptor.addMethod(methodName, method.functionDescriptor);
    }

    // We compile the method and create a static method handle field that points to the method
    // so that we can pass the method by value (by passing the method handle).
    String       wrapperMethodName = method.wrapper.functionDescriptor.implementingMethod;
    String       staticHandleName  = Utils.staticHandleName(wrapperMethodName);
    FieldVisitor handleVar          = cv.visitField(ACC_PUBLIC | ACC_STATIC | ACC_FINAL | ACC_SYNTHETIC, staticHandleName, JactlMethodHandle.TYPE_DESCRIPTOR, null, null);
    handleVar.visitEnd();
    if (!method.isStatic() && method.isClosure()) {
      // For non-static closures we also create a non-static method handle for the wrapper method
      // that will be bound to the instance. For non-static functions we bind the handle when we
      // compile the declaration and store it in the variable.
      String instanceHandleName = Utils.handleName(wrapperMethodName);
      handleVar = cv.visitField(ACC_PUBLIC | ACC_SYNTHETIC, instanceHandleName, JactlMethodHandle.TYPE_DESCRIPTOR, null, null);
      handleVar.visitEnd();

      // Add code to constructor to initialise this handle
      constructor.visitVarInsn(ALOAD, 0);
      constructor.visitFieldInsn(GETSTATIC, internalName, staticHandleName, JactlMethodHandle.TYPE_DESCRIPTOR);
      constructor.visitVarInsn(ALOAD, 0);
      constructor.visitMethodInsn(INVOKEVIRTUAL, "io/jactl/runtime/JactlMethodHandle", "bindTo", "(Ljava/lang/Object;)Lio/jactl/runtime/JactlMethodHandle;", false);
      constructor.visitFieldInsn(PUTFIELD, internalName, instanceHandleName, JactlMethodHandle.TYPE_DESCRIPTOR);
    }

    doCompileMethod(method, methodName, false);
    // For all methods that have parameters (apart from script main method), we generate a wrapper
    // method to handle filling in of optional parameter values and to support named parameter
    // invocation
    doCompileMethod(method.wrapper, wrapperMethodName, false);
    addHandleToClass(method);
  }

  protected void doCompileMethod(Expr.FunDecl method, String methodName, boolean isScriptMain) {
    // Wrapper methods can't be final
    assert !method.functionDescriptor.isFinal || !method.isWrapper;

    // Parameter types: heapLocals + params
    MethodVisitor mv = cv.visitMethod(ACC_PUBLIC | (method.isStatic() ? ACC_STATIC : 0) | (method.functionDescriptor.isFinal || method.isClosure() ? ACC_FINAL : 0),
                                      methodName,
                                      MethodCompiler.getMethodDescriptor(method),
                                      null, null);
    mv.visitCode();

    MethodCompiler methodCompiler = new MethodCompiler(this, method, methodName, mv);
    methodCompiler.compile();
    mv.visitEnd();

    if (method.functionDescriptor.isAsync()) {
      emitContinuationWrapper(method);
    }
  }

  // Create a continuation method for every async method. The continuation method takes a single Continuation argument
  // and extracts the parameter values before invoking the underlying function or function wrapper as needed when
  // continuing from an async suspend.
  protected void emitContinuationWrapper(Expr.FunDecl funDecl) {
    String methodName = Utils.continuationMethod(funDecl.functionDescriptor.implementingMethod);
    MethodVisitor mv = cv.visitMethod(ACC_PUBLIC + (funDecl.isStatic() ? ACC_STATIC : 0), methodName,
                                      Type.getMethodDescriptor(Utils.OBJECT_TYPE, Utils.CONTINUATION_TYPE),
                                      null, null);
    mv.visitCode();

    // Load parameters from the Continuation and invoke the function
    int slot = 0;
    if (!funDecl.isStatic()) {
      mv.visitVarInsn(ALOAD, slot++);
    }
    int continuationSlot = slot++;

    // Generate code for loading saved parameter values back onto stack
    int numHeapLocals = funDecl.heapLocals.size();
    for (int i = 0; i < numHeapLocals; i++, slot++) {
      Utils.loadStoredValue(mv, continuationSlot, slot, HEAPLOCAL, context);
    }

    mv.visitVarInsn(ALOAD, continuationSlot);   // Continuation
    if (funDecl.functionDescriptor.needsLocation) {
      Utils.loadStoredValue(mv, continuationSlot, slot++, STRING, context);
      Utils.loadStoredValue(mv, continuationSlot, slot++, INT, context);
    }

    // Load parameter values from our long[] or Object[] in the Continuation.
    // The index into the long[]/Object[] will be paramIdx + heapLocals.size() since the parameters come immediately
    // after the heaplocals (and the Continuation that we don't store).
    for (int i = 0; i < funDecl.parameters.size(); i++, slot++) {
      // If we are a scriptMain and slot is for our globals (globalsVar() will return -1 if not scriptMain)
      if (slot == funDecl.globalsVar()) {
        Utils.loadConst(mv, null, context);       // no need to restore globals since we previously stored it in a field
        continue;
      }
      final Expr.VarDecl declExpr = funDecl.parameters.get(i).declExpr;
      JactlType          type     = declExpr.isPassedAsHeapLocal ? HEAPLOCAL : declExpr.type;
      Utils.loadStoredValue(mv, continuationSlot, slot, type, context);
      if (type.is(LONG, DOUBLE)) {
        slot++;
      }
    }

    // INVOKESTATIC or INVOKESPECIAL to make sure we don't get overridden method (if child class has overridden us).
    mv.visitMethodInsn(funDecl.isStatic() ? INVOKESTATIC : INVOKESPECIAL, internalName, funDecl.functionDescriptor.implementingMethod, MethodCompiler.getMethodDescriptor(funDecl), false);
    Utils.box(mv, funDecl.returnType);   // Box if primitive
    mv.visitInsn(ARETURN);               // Always return Object from continuation wrapper

    mv.visitMaxs(0, 0);
    mv.visitEnd();
  }

  public void defineField(String name, Expr.VarDecl varDecl) {
    int flags = varDecl.isConstVar ? ACC_STATIC | ACC_FINAL : 0;
    if (varDecl.isFinal) {
      flags |= ACC_FINAL;
    }
    FieldVisitor fieldVisitor = cv.visitField(ACC_PUBLIC | flags, name, varDecl.type.descriptor(), null, null);
    fieldVisitor.visitEnd();

    // If not an internal field
    if (!name.startsWith(JACTL_PREFIX)) {
      // Initialise static fields
      if (varDecl.isConstVar) {
        // Store the field value (since it is a constant) in the static map of field/methods
        classInit.visitFieldInsn(GETSTATIC, internalName, Utils.JACTL_STATIC_FIELDS_METHODS_MAP, MAP.descriptor());
        Utils.loadConst(classInit, name, context);

        // TODO: Need to something about List/Map values here (and wrap them in Collections.immutableList() etc)
        // ... or not support them...
        Utils.loadConst(classInit, varDecl.initialiser.constValue, context);
        if (varDecl.type.is(ANY)) {
          Utils.box(classInit, varDecl.initialiser.type);
        }
        classInit.visitInsn(varDecl.type.is(LONG,DOUBLE) ? DUP2 : DUP);
        classInit.visitFieldInsn(PUTSTATIC, internalName, name, varDecl.type.descriptor());

        Utils.box(classInit, varDecl.type);
        classInit.visitMethodInsn(INVOKEINTERFACE, "java/util/Map", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", true);
      }
      else {
        // Add code to class initialiser to find a VarHandle and add to our static fieldsAndMethods map
        classInit.visitFieldInsn(GETSTATIC, internalName, Utils.JACTL_FIELDS_METHODS_MAP, MAP.descriptor());
        Utils.loadConst(classInit, name, context);

        classInit.visitLdcInsn(classType);
        classInit.visitLdcInsn(name);
        classInit.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Class", "getField", "(Ljava/lang/String;)Ljava/lang/reflect/Field;", false);

        classInit.visitMethodInsn(INVOKEINTERFACE, "java/util/Map", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", true);
      }
    }
  }

  boolean debug(int level) {
    return context.debugLevel >= level;
  }

  boolean annotate() {
    return context.debugLevel == 4;
  }

  //////////////////////////////////////

  protected void compileJactlObjectFunctions() {
    // Only generate Json and Checkpoint functions if there are no fields that are hosts classes since we
    // have no access to fields for host class types
    compileToJsonFunction();
    compileFromJsonFunction();
    if (!classDescriptor.hasHostClassFields() && context.isAsync) {
      compileCheckpointFunction();
      compileRestoreFunction();
    }
    compileInitNoAsync();
    compileEqualsFunction();
    compileHashCodeFunction();
  }

  private void compileEqualsFunction() {
    MethodVisitor mv = cv.visitMethod(ACC_PUBLIC, "equals", "(Ljava/lang/Object;)Z", null, null);
    mv.visitCode();

    Label blockStart = new Label();
    Label blockEnd   = new Label();
    Label catchLabel = new Label();
    mv.visitTryCatchBlock(blockStart, blockEnd, catchLabel, "java/lang/StackOverflowError");
    mv.visitLabel(blockStart);

    mv.visitVarInsn(ALOAD, 0);
    mv.visitVarInsn(ALOAD, 1);
    Label notEqual = new Label();
    mv.visitJumpInsn(IF_ACMPNE, notEqual);
    mv.visitInsn(ICONST_1);
    mv.visitInsn(IRETURN);
    mv.visitLabel(notEqual);
    mv.visitVarInsn(ALOAD, 1);
    mv.visitTypeInsn(INSTANCEOF, classDescriptor.getInternalName());
    Label isInstanceof = new Label();
    mv.visitJumpInsn(IFNE, isInstanceof);
    mv.visitInsn(ICONST_0);
    mv.visitInsn(IRETURN);
    mv.visitLabel(isInstanceof);
    mv.visitVarInsn(ALOAD, 0);
    mv.visitVarInsn(ALOAD, 1);
    ClassDescriptor baseClass = classDescriptor.getBaseClass();
    if (baseClass != null) {
      mv.visitMethodInsn(INVOKESPECIAL, baseClass.getInternalName(), "equals", "(Ljava/lang/Object;)Z", false);
      Label superIsEqual = new Label();
      mv.visitJumpInsn(IFNE, superIsEqual);
      mv.visitInsn(ICONST_0);
      mv.visitInsn(IRETURN);
      mv.visitLabel(superIsEqual);
    }
    mv.visitVarInsn(ALOAD, 1);
    mv.visitTypeInsn(CHECKCAST, classDescriptor.getInternalName());
    mv.visitVarInsn(ASTORE, 2);

    Label fieldNotEquals = new Label();
    for (Map.Entry<String,JactlType> field: classDescriptor.getFields()) {
      JactlType type = field.getValue();
      mv.visitVarInsn(ALOAD, 0);
      mv.visitFieldInsn(GETFIELD, classDescriptor.getInternalName(), field.getKey(), type.descriptor());
      mv.visitVarInsn(ALOAD, 2);
      mv.visitFieldInsn(GETFIELD, classDescriptor.getInternalName(), field.getKey(), type.descriptor());
      if (type.is(ARRAY)) {
        mv.visitMethodInsn(INVOKESTATIC, "java/util/Objects", "deepEquals", "(Ljava/lang/Object;Ljava/lang/Object;)Z", false);
        mv.visitJumpInsn(IFEQ, fieldNotEquals);
      }
      else if (!type.isPrimitive()) {
        mv.visitMethodInsn(INVOKESTATIC, "java/util/Objects", "equals", "(Ljava/lang/Object;Ljava/lang/Object;)Z", false);
        mv.visitJumpInsn(IFEQ, fieldNotEquals);
      }
      else {
        switch (type.getType()) {
          case BOOLEAN:
          case BYTE:
          case INT:
            mv.visitJumpInsn(IF_ICMPNE, fieldNotEquals);
            break;
          case LONG:
            mv.visitInsn(LCMP);
            mv.visitJumpInsn(IFNE, fieldNotEquals);
            break;
          case DOUBLE:
            mv.visitMethodInsn(INVOKESTATIC, "java/lang/Double", "compare", "(DD)I", false);
            mv.visitJumpInsn(IFNE, fieldNotEquals);
            break;
          default:
            throw new IllegalStateException("Internal error: unexpected type " + type);
        }
      }
    }
    mv.visitInsn(ICONST_1);
    mv.visitInsn(IRETURN);
    mv.visitLabel(fieldNotEquals);
    mv.visitInsn(ICONST_0);
    mv.visitInsn(IRETURN);

    mv.visitLabel(blockEnd);
    mv.visitLabel(catchLabel);

    mv.visitVarInsn(ASTORE, 2);
    mv.visitTypeInsn(NEW, "io/jactl/runtime/RuntimeError");
    mv.visitInsn(DUP);
    mv.visitTypeInsn(NEW, "java/lang/StringBuilder");
    mv.visitInsn(DUP);
    mv.visitMethodInsn(INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "()V", false);
    mv.visitLdcInsn("Self-referential data-structure detected in ");
    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
    mv.visitVarInsn(ALOAD, 0);
    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Class", "getName", "()Ljava/lang/String;", false);
    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
    mv.visitLdcInsn(".hashCode()");
    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "toString", "()Ljava/lang/String;", false);
    mv.visitLdcInsn(classDecl.location.getSource());
    Utils.loadConst(mv, classDecl.location.getOffset(), context);
    mv.visitVarInsn(ALOAD, 2);
    Utils.loadConst(mv, false, context);
    mv.visitMethodInsn(INVOKESPECIAL, "io/jactl/runtime/RuntimeError", "<init>", "(Ljava/lang/String;Ljava/lang/String;ILjava/lang/Throwable;Z)V", false);
    mv.visitInsn(ATHROW);

    mv.visitMaxs(0, 0);
    mv.visitEnd();
  }

  private void compileHashCodeFunction() {
    MethodVisitor mv = cv.visitMethod(ACC_PUBLIC, "hashCode", Type.getMethodDescriptor(Utils.INT_TYPE),
                                      null, null);
    mv.visitCode();

    Label blockStart = new Label();
    Label blockEnd   = new Label();
    Label catchLabel = new Label();
    mv.visitTryCatchBlock(blockStart, blockEnd, catchLabel, "java/lang/StackOverflowError");
    mv.visitLabel(blockStart);
    ClassDescriptor baseClass = classDescriptor.getBaseClass();
    Utils.loadConst(mv, (baseClass == null ? 0 : 1) + classDescriptor.getFields().size(), context);
    mv.visitTypeInsn(ANEWARRAY, "java/lang/Object");
    int i = 0;
    if (baseClass != null) {
      mv.visitInsn(DUP);
      Utils.loadConst(mv, i++, context);
      mv.visitVarInsn(ALOAD, 0);
      mv.visitMethodInsn(INVOKESPECIAL, baseClass.getInternalName(), "hashCode", "()I", false);
      mv.visitMethodInsn(INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;", false);
      mv.visitInsn(AASTORE);
    }
    for (Map.Entry<String,JactlType> field: classDescriptor.getFields()) {
      mv.visitInsn(DUP);
      Utils.loadConst(mv, i++, context);
      mv.visitVarInsn(ALOAD, 0);
      JactlType type = field.getValue();
      mv.visitFieldInsn(GETFIELD, classDescriptor.getInternalName(), field.getKey(), type.descriptor());
      if (type.is(ARRAY)) {
        String typeDescriptor = type.getArrayElemType().isPrimitive() ? type.descriptor(): "[Ljava/lang/Object;";
        mv.visitMethodInsn(INVOKESTATIC, "java/util/Arrays", "hashCode", "(" + typeDescriptor + ")I", false);
        Utils.box(mv, JactlType.INT);
      }
      else {
        Utils.box(mv, type);
      }
      mv.visitInsn(AASTORE);
    }
    mv.visitMethodInsn(INVOKESTATIC, "java/util/Objects", "hash", "([Ljava/lang/Object;)I", false);
    mv.visitInsn(IRETURN);

    mv.visitLabel(blockEnd);
    mv.visitLabel(catchLabel);

    mv.visitVarInsn(ASTORE, 1);
    mv.visitTypeInsn(NEW, "io/jactl/runtime/RuntimeError");
    mv.visitInsn(DUP);
    mv.visitTypeInsn(NEW, "java/lang/StringBuilder");
    mv.visitInsn(DUP);
    mv.visitMethodInsn(INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "()V", false);
    mv.visitLdcInsn("Self-referential data-structure detected in ");
    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
    mv.visitVarInsn(ALOAD, 0);
    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Class", "getName", "()Ljava/lang/String;", false);
    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
    mv.visitLdcInsn(".hashCode()");
    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false);
    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/StringBuilder", "toString", "()Ljava/lang/String;", false);
    mv.visitLdcInsn(classDecl.location.getSource());
    Utils.loadConst(mv, classDecl.location.getOffset(), context);
    mv.visitVarInsn(ALOAD, 1);
    Utils.loadConst(mv, false, context);
    mv.visitMethodInsn(INVOKESPECIAL, "io/jactl/runtime/RuntimeError", "<init>", "(Ljava/lang/String;Ljava/lang/String;ILjava/lang/Throwable;Z)V", false);
    mv.visitInsn(ATHROW);

    mv.visitMaxs(0, 0);
    mv.visitEnd();
  }

  private void compileToJsonFunction() {
    final int THIS_SLOT      = 0;
    final int BUFF_SLOT      = 1;
    final int FIRST_SLOT     = 2;
    final int ARR_SLOT_START = 3;
    MethodVisitor mv = cv.visitMethod(ACC_PUBLIC, Utils.JACTL_WRITE_JSON, Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.JSON_ENCODER_TYPE),
                                      null, null);
    BiConsumer<String, Class> invoke = (method,type) -> mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_ENCODER_INTERNAL, method,
                                                                           Type.getMethodDescriptor(Utils.VOID_TYPE, Type.getType(type)),
                                                                           false);

    mv.visitCode();
    mv.visitVarInsn(ALOAD, BUFF_SLOT);
    Utils.loadConst(mv, '{', context);
    invoke.accept("writeByte", char.class);
    boolean notFirstOutput = false;
    boolean first = true;
    boolean usingFirstSlot = false;
    for (Iterator<Map.Entry<String, JactlType>> iter = classDescriptor.getAllFieldsStream().iterator(); iter.hasNext(); ) {
      Map.Entry<String, JactlType> f     = iter.next();
      String                       field = f.getKey();
      JactlType type  = f.getValue();
      if (!type.isPrimitive()) {
        if (first) {
          // If we are first, and we are not a primitive then we need to initialise flag to know whether we have
          // output any field yet or not
          Utils.loadConst(mv, 0, context);         // 0 - first, non-zero for anything else
          mv.visitVarInsn(ISTORE, FIRST_SLOT);
          usingFirstSlot = true;
        }
      }

      if (notFirstOutput) {
        mv.visitVarInsn(ALOAD, BUFF_SLOT);
        Utils.loadConst(mv, ',', context);
        invoke.accept("writeByte", char.class);
      }
      else
      if (usingFirstSlot) {
        if (!first) {
          Label isFirst = new Label();
          mv.visitVarInsn(ILOAD, FIRST_SLOT);
          mv.visitJumpInsn(IFEQ, isFirst);
          mv.visitVarInsn(ALOAD, BUFF_SLOT);
          Utils.loadConst(mv, ',', context);
          invoke.accept("writeByte", char.class);
          mv.visitLabel(isFirst);
        }
        mv.visitIincInsn(FIRST_SLOT, 1);
      }

      if (type.isPrimitive()) {
        notFirstOutput = true;   // Definitely know that we have output something since primitives can't be null
      }

      mv.visitVarInsn(ALOAD, BUFF_SLOT);
      Utils.loadConst(mv, field, context);
      invoke.accept("writeString", String.class);

      mv.visitVarInsn(ALOAD, BUFF_SLOT);
      Utils.loadConst(mv, ':', context);
      invoke.accept("writeByte", char.class);
      mv.visitVarInsn(ALOAD, BUFF_SLOT);
      mv.visitVarInsn(ALOAD, THIS_SLOT);
      mv.visitFieldInsn(GETFIELD, internalName, field, type.descriptor());
      writeField(field, mv, type, invoke, ARR_SLOT_START);
      first = false;
    }
    mv.visitVarInsn(ALOAD, BUFF_SLOT);
    Utils.loadConst(mv, '}', context);
    invoke.accept("writeByte", char.class);
    mv.visitInsn(RETURN);

    mv.visitMaxs(0, 0);
    mv.visitEnd();
  }

  // Expect on stack: ...JsonEncoder,fieldValue
  private void writeField(String field, MethodVisitor mv, JactlType type, BiConsumer<String, Class> invoke, int arraySlots) {
    final int THIS_SLOT    = 0;
    final int BUFF_SLOT    = 1;
    final int FIRST_SLOT   = 2;
    final int ARR_IDX_SLOT = arraySlots;
    final int ARR_SLOT     = arraySlots + 1;
    switch (type.getType()) {
      case BYTE:    invoke.accept("writeInt", byte.class);          break;
      case INT:     invoke.accept("writeInt", int.class);           break;
      case BOOLEAN: invoke.accept("writeBoolean", boolean.class);   break;
      case LONG:    invoke.accept("writeLong", long.class);         break;
      case DOUBLE:  invoke.accept("writeDouble", double.class);     break;
      case STRING: {
        invoke.accept("writeString", String.class);
        break;
      }
      case DECIMAL: {
        invoke.accept("writeDecimal", BigDecimal.class);
        break;
      }
      case INSTANCE: {
        if (type.isHostClass()) {
          mv.visitInsn(POP);
          Utils.loadConst(mv, "Field " + field + ": toJson() not available for host class " + type.getJavaClass().getName(), context);
          mv.visitMethodInsn(INVOKEVIRTUAL, JSON_ENCODER_INTERNAL, "error", Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.STRING_TYPE), false);
          break;
        }
        if (type.isRegisteredType()) {
          // if toJson() registered...
          String     fullClassName = type.getJactlClassDescriptor().getJavaPackagedName();
          JactlClass jactlClass    = context.getRegisteredClasses().getJactlClass(fullClassName);
          if (jactlClass != null && jactlClass.jsonEncoder != null) {
            // Invoke the registered BiFunction for encoding, passing it jsonEncoder,fieldValue
            String internalHelperName = jactlClass.helperClassName.replaceAll("\\.", "/");
            mv.visitFieldInsn(GETSTATIC, internalHelperName, Utils.JACTL_TO_JSON_HANDLER, Utils.BICONSUMER_DESCRIPTOR);
            // move toJson BiConsumer to before encoder/field
            mv.visitInsn(DUP_X2);
            mv.visitInsn(POP);
            // Invoke BiConsumer.accept()
            mv.visitMethodInsn(INVOKEINTERFACE, Utils.BICONSUMER_INTERNAL, "accept", Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.OBJECT_TYPE, Utils.OBJECT_TYPE), true);
          }
          else {
            mv.visitInsn(POP);
            Utils.loadConst(mv, "Field " + field + ": toJson() not available for registered type " + fullClassName, context);
            mv.visitMethodInsn(INVOKEVIRTUAL, JSON_ENCODER_INTERNAL, "error", Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.STRING_TYPE), false);
          }
          break;
        }
        
        Label NULL_VAL = new Label();
        Label NEXT     = new Label();
        mv.visitInsn(DUP);
        mv.visitJumpInsn(IFNULL, NULL_VAL);
        mv.visitInsn(SWAP);
        mv.visitMethodInsn(INVOKEINTERFACE, Utils.JACTL_OBJECT_INTERNAL, Utils.JACTL_WRITE_JSON,
                           Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.JSON_ENCODER_TYPE),
                           true);
        mv.visitJumpInsn(GOTO, NEXT);
NULL_VAL: mv.visitLabel(NULL_VAL);
        mv.visitInsn(POP);
        mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_ENCODER_INTERNAL, "writeNull",
                           Type.getMethodDescriptor(Utils.VOID_TYPE), false);
NEXT:   mv.visitLabel(NEXT);
        break;
      }
      case ARRAY: {
        Label NULL_VAL = new Label();
        Label NEXT     = new Label();
        mv.visitVarInsn(ASTORE, ARR_SLOT);
        mv.visitInsn(POP);
        mv.visitVarInsn(ALOAD, ARR_SLOT);
        mv.visitJumpInsn(IFNULL, NULL_VAL);
        mv.visitVarInsn(ALOAD, BUFF_SLOT);
        Utils.loadConst(mv, '[', context);     // JsonEncoder is currently on stack
        invoke.accept("writeByte", char.class);
        Label LOOP     = new Label();
        Label END_LOOP = new Label();
        Utils.loadConst(mv, 0, context);
        mv.visitVarInsn(ISTORE, ARR_IDX_SLOT);
LOOP:   mv.visitLabel(LOOP);
        mv.visitVarInsn(ALOAD, ARR_SLOT);
        mv.visitInsn(ARRAYLENGTH);
        mv.visitVarInsn(ILOAD, ARR_IDX_SLOT);
        mv.visitJumpInsn(IF_ICMPLE, END_LOOP);
        mv.visitVarInsn(ILOAD, ARR_IDX_SLOT);
        Label FIRST = new Label();
        mv.visitJumpInsn(IFEQ, FIRST);
        mv.visitVarInsn(ALOAD, BUFF_SLOT);
        Utils.loadConst(mv, ',', context);
        invoke.accept("writeByte", char.class);
FIRST:  mv.visitLabel(FIRST);
        mv.visitVarInsn(ALOAD, BUFF_SLOT);
        mv.visitVarInsn(ALOAD, ARR_SLOT);
        mv.visitVarInsn(ILOAD, ARR_IDX_SLOT);
        Utils.loadArrayElement(mv, type.getArrayElemType(), context);
        writeField(field, mv, type.getArrayElemType(), invoke, arraySlots + 2);
        mv.visitIincInsn(ARR_IDX_SLOT, 1);
        mv.visitJumpInsn(GOTO, LOOP);
END_LOOP: mv.visitLabel(END_LOOP);
        mv.visitVarInsn(ALOAD, BUFF_SLOT);
        Utils.loadConst(mv, ']', context);
        invoke.accept("writeByte", char.class);
        mv.visitJumpInsn(GOTO, NEXT);
NULL_VAL: mv.visitLabel(NULL_VAL);
        mv.visitVarInsn(ALOAD, BUFF_SLOT);
        Utils.loadConst(mv, "null", context);
        invoke.accept("writeBareString", String.class);
NEXT:   mv.visitLabel(NEXT);
        break;
      }
      default:
        invoke.accept("writeObj", Object.class);
        break;
    }
  }

  private void compileFromJsonFunction() {
    final int THIS_SLOT      = 0;
    final int DECODER_SLOT   = 1;
    final int FIRST_SLOT     = 2;   // Records whether we are decoding first field
    final int TMP_OBJ        = 3;
    final int TMP_LONG       = 4;  // two slots
    final int DUP_FLAGS      = 6;  // two slots per flag
    // Need for array and array index. If multi-dimensions we use extra two slots for each dimension
    final int ARR_SLOTS      = DUP_FLAGS + 2 + 2 * classDecl.fields.size() / 64;

    MethodVisitor mv = cv.visitMethod(ACC_PUBLIC, Utils.JACTL_READ_JSON, Type.getMethodDescriptor(Utils.LONG_ARR_TYPE, Utils.JSON_DECODER_TYPE),
                                      null, null);
    mv.visitCode();
    mv.visitVarInsn(ALOAD, DECODER_SLOT);
    Utils.loadConst(mv, '{', context);
    mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL, "expectOrNull", Type.getMethodDescriptor(Utils.BOOLEAN_TYPE, Utils.CHAR_TYPE), false);
    Label BRACE = new Label();
    mv.visitJumpInsn(IFNE, BRACE);
    // Was null so return null value
    mv.visitInsn(ACONST_NULL);
    mv.visitInsn(ARETURN);

    // We need to build a list of field hashCodes in sort order with each entry being a list of fields that map
    // to that hash. This will be used to build the lookupTable for our switch on field name.
    // We get all fields, including fields from our base classes.
    List<String>               fieldNames   = classDecl.classDescriptor.getAllFieldNames();
    Map<Integer, List<String>> fieldNameMap = new HashMap<>();
    for (String s : fieldNames) {
      fieldNameMap.computeIfAbsent(s.hashCode(), k -> new ArrayList<>()).add(s);
    }
    List<Integer> hashCodeList = new ArrayList<>();
    for (Integer integer : fieldNameMap.keySet()) {
      hashCodeList.add(integer);
    }
    hashCodeList.sort(null);
    Label[]       fieldLabels  = IntStream.range(0, fieldNameMap.size()).mapToObj(i -> new Label()).toArray(Label[]::new);

BRACE: mv.visitLabel(BRACE);
    int numFlagSlots = fieldNames.size() / 64 + 1;
    // Initialise flags we use to detect duplicate fields to 0
    IntStream.range(0, numFlagSlots).forEach(i -> {
      mv.visitInsn(LCONST_0);
      mv.visitVarInsn(LSTORE, DUP_FLAGS + i * 2);
    });

    mv.visitInsn(ICONST_0);
    mv.visitVarInsn(ISTORE, FIRST_SLOT);
    Label LOOP     = new Label();
    Label NOT_END  = new Label();
    Label END_LOOP = new Label();
    Label FIRST    = new Label();
    Label ERROR    = new Label();
    Label COMMA    = new Label();
    Label QUOTE    = new Label();

LOOP: mv.visitLabel(LOOP);
    mv.visitVarInsn(ALOAD, DECODER_SLOT);
    mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL, "nextChar", Type.getMethodDescriptor(Utils.CHAR_TYPE), false);
    mv.visitInsn(DUP);
    Utils.loadConst(mv, '}', context);
    mv.visitJumpInsn(IF_ICMPNE, NOT_END);
    mv.visitInsn(POP);
    mv.visitJumpInsn(GOTO, END_LOOP);

NOT_END: mv.visitLabel(NOT_END);
    mv.visitVarInsn(ILOAD, FIRST_SLOT);
    mv.visitJumpInsn(IFEQ, FIRST);
    mv.visitInsn(DUP);
    Utils.loadConst(mv, ',', context);
    mv.visitJumpInsn(IF_ICMPEQ, COMMA);
    Utils.loadConst(mv, "Expecting ',' or '}' but got ", context);

ERROR: mv.visitLabel(ERROR);
    // Expect on stack:  ...char,errMsg
    mv.visitVarInsn(ALOAD, DECODER_SLOT);
    mv.visitInsn(DUP_X2);
    mv.visitInsn(POP);
    mv.visitInsn(SWAP);
    mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL, "error",
                       Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.STRING_TYPE, Utils.CHAR_TYPE), false);
    mv.visitInsn(ACONST_NULL);
    mv.visitInsn(ATHROW);

COMMA: mv.visitLabel(COMMA);
    mv.visitInsn(POP);
    mv.visitVarInsn(ALOAD, DECODER_SLOT);
    mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL, "nextChar", Type.getMethodDescriptor(Utils.CHAR_TYPE), false);
FIRST: mv.visitLabel(FIRST);
    mv.visitInsn(DUP);
    Utils.loadConst(mv, '"', context);
    mv.visitJumpInsn(IF_ICMPEQ, QUOTE);
    Utils.loadConst(mv, "Expecting '\"' but got ", context);
    mv.visitJumpInsn(GOTO, ERROR);
QUOTE: mv.visitLabel(QUOTE);
    mv.visitInsn(POP);
    mv.visitIincInsn(FIRST_SLOT, 1);
    mv.visitVarInsn(ALOAD, DECODER_SLOT);
    mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL, "decodeString", Type.getMethodDescriptor(Utils.STRING_TYPE), false);
    mv.visitInsn(DUP);
    mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "hashCode", "()I", false);

    Label   DEFAULT_LABEL = new Label();
    Label   DUP_FOUND     = new Label();

    int[] arr   = new int[10];
    int   count = 0;
    for (Integer integer : hashCodeList) {
      int i1 = integer;
      if (arr.length == count) arr = Arrays.copyOf(arr, count * 2);
      arr[count++] = i1;
    }
    arr = Arrays.copyOfRange(arr, 0, count);
    mv.visitLookupSwitchInsn(DEFAULT_LABEL, arr, fieldLabels);
    for (int h = 0; h < hashCodeList.size(); h++) {
      mv.visitLabel(fieldLabels[h]);
      List<String> hashFields = fieldNameMap.get(hashCodeList.get(h));   // Fields with same hash
      Label        NEXT       = null;
      for (int hashIdx = 0; hashIdx < hashFields.size(); hashIdx++) {
        if (NEXT != null && NEXT != DEFAULT_LABEL) {
NEXT:     mv.visitLabel(NEXT);
        }
        NEXT = hashIdx == hashFields.size() - 1 ? DEFAULT_LABEL : new Label();
        String fieldName = hashFields.get(hashIdx);
        // Find field index by searching for field name in list of field names
        // (TODO: optimise if necessary to eliminate linear search to improve compile time performance)
        int fidx = fieldNames.indexOf(fieldName);
        mv.visitInsn(DUP);
        Utils.loadConst(mv, fieldName, context);
        mv.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false);
        mv.visitJumpInsn(IFEQ, NEXT);    // No match even though hashcode matched
        mv.visitInsn(POP);
        // Make sure we haven't already decoded a value for this field by storing a flag in a local long of 64 flags, one
        // per field (we overflow to multiple 64 bit longs if necessary)
        int shift = fidx % 64;                      // which bit to test/set
        int flag  = DUP_FLAGS + (fidx / 64) * 2;    // which of our longs to use
        Utils.loadConst(mv, 1L << shift, context);
        mv.visitVarInsn(LLOAD, flag);
        mv.visitInsn(LAND);
        mv.visitInsn(LCONST_0);
        mv.visitInsn(LCMP);
        Label NO_DUP = new Label();
        mv.visitJumpInsn(IFEQ, NO_DUP);
        Utils.loadConst(mv, fieldName, context);
        mv.visitJumpInsn(GOTO, DUP_FOUND);
NO_DUP: mv.visitLabel(NO_DUP);
        Utils.loadConst(mv, 1L << shift, context);
        mv.visitVarInsn(LLOAD, flag);
        mv.visitInsn(LOR);
        mv.visitVarInsn(LSTORE, flag);          // set flag to remember we have seen this field
        mv.visitVarInsn(ALOAD, DECODER_SLOT);
        Utils.loadConst(mv, ':', context);
        mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL, "expect", Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.CHAR_TYPE), false);
        mv.visitVarInsn(ALOAD, THIS_SLOT);
        JactlType type = getField(fieldName);
        readJsonField(mv, type, fieldName, ERROR, DECODER_SLOT, TMP_OBJ, ARR_SLOTS);
        mv.visitFieldInsn(PUTFIELD, internalName, fieldName, type.descriptor());
        mv.visitJumpInsn(GOTO, LOOP);
      }
    }
DEFAULT_LABEL: mv.visitLabel(DEFAULT_LABEL);
    Utils.loadConst(mv, " field in JSON data does not exist in " + className, context);
    mv.visitMethodInsn(INVOKEVIRTUAL, Utils.STRING_INTERNAL, "concat", Type.getMethodDescriptor(Utils.STRING_TYPE, Utils.STRING_TYPE), false);
    mv.visitVarInsn(ALOAD, DECODER_SLOT);
    mv.visitInsn(SWAP);
    mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL, "error",
                       Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.STRING_TYPE), false);
    mv.visitInsn(ACONST_NULL);
    mv.visitInsn(ATHROW);

DUP_FOUND: mv.visitLabel(DUP_FOUND);
    Utils.loadConst(mv, "Field '", context);
    mv.visitInsn(SWAP);
    mv.visitMethodInsn(INVOKEVIRTUAL, Utils.STRING_INTERNAL, "concat", Type.getMethodDescriptor(Utils.STRING_TYPE, Utils.STRING_TYPE), false);
    Utils.loadConst(mv, "' for class " + className + " appears multiple times in JSON data", context);
    mv.visitMethodInsn(INVOKEVIRTUAL, Utils.STRING_INTERNAL, "concat", Type.getMethodDescriptor(Utils.STRING_TYPE, Utils.STRING_TYPE), false);
    mv.visitVarInsn(ALOAD, DECODER_SLOT);
    mv.visitInsn(SWAP);
    mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL, "error",
                       Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.STRING_TYPE), false);
    mv.visitInsn(ACONST_NULL);
    mv.visitInsn(ATHROW);

END_LOOP: mv.visitLabel(END_LOOP);

    // Generate flags which are set for mandatory fields and then check that all mandatory fields have a value
    long[] mandatoryFlags = new long[fieldNames.size() / 64 + 1];
    int mandatoryCount = 0;
    long[] optionalFlags  = new long[fieldNames.size() / 64 + 1];
    int optionalCount = 0;
    for (int i = 0; i < fieldNames.size(); i++) {
      int     m           = i / 64;
      int     b           = i % 64;
      String  fieldName   = fieldNames.get(i);
      boolean isMandatory = isMandatory(fieldName);
      if (isMandatory) {
        mandatoryFlags[m] |= (1L << b);
        mandatoryCount++;
      }
      else {
        optionalFlags[m] |= (1L << b);
        optionalCount++;
      }
    }

    if (mandatoryCount > 0) {
      Label MISSING_FIELDS = new Label();
      for (int i = 0; i < mandatoryFlags.length; i++) {
        if (mandatoryFlags[i] == 0) {
          continue;
        }
        Utils.loadConst(mv, i, context);
        mv.visitVarInsn(LLOAD, DUP_FLAGS + i * 2);
        Utils.loadConst(mv, mandatoryFlags[i], context);
        mv.visitInsn(LAND);
        Utils.loadConst(mv, mandatoryFlags[i], context);
        mv.visitInsn(LXOR);
        mv.visitInsn(DUP2);
        mv.visitInsn(LCONST_0);
        mv.visitInsn(LCMP);
        mv.visitJumpInsn(IFNE, MISSING_FIELDS);
        mv.visitInsn(POP2); // xor value
        mv.visitInsn(POP);  // i
      }

      Label MISSING_FLAGS = new Label();
      mv.visitJumpInsn(GOTO, MISSING_FLAGS);
MISSING_FIELDS: mv.visitLabel(MISSING_FIELDS);
      mv.visitVarInsn(LSTORE, TMP_LONG);
      mv.visitVarInsn(ALOAD, DECODER_SLOT);
      mv.visitInsn(SWAP);         // swap with i which is still on stack
      mv.visitVarInsn(LLOAD, TMP_LONG);
      mv.visitVarInsn(ALOAD, THIS_SLOT);
      mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL, "missingFields",
                         Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.INT_TYPE, Utils.LONG_TYPE, Utils.JACTL_OBJECT_TYPE),
                         false);
      mv.visitInsn(ACONST_NULL);
      mv.visitInsn(ATHROW);

MISSING_FLAGS: mv.visitLabel(MISSING_FLAGS);
    }

    if (optionalCount > 0) {
      // Work out what optional fields are missing and return array of longs with flags
      // NOTE: We reserve a bit in the flags for each field whether optional or not.
      //       We could be smarter and only use bits for optional fields but that would
      //       require generating code to iterate through the field flags to then set
      //       these other flags. Easier just to return the field flags we have.
      Utils.loadConst(mv, optionalFlags.length, context);
      mv.visitIntInsn(NEWARRAY, T_LONG);
      for (int flag = 0; flag < optionalFlags.length; flag++) {
        mv.visitInsn(DUP);
        Utils.loadConst(mv, flag, context);
        if (optionalFlags[flag] == 0) {
          Utils.loadConst(mv, 0L, context);
        }
        else {
          mv.visitVarInsn(LLOAD, DUP_FLAGS + flag*2);
          Utils.loadConst(mv, optionalFlags[flag], context);
          mv.visitInsn(LAND);
          Utils.loadConst(mv, optionalFlags[flag], context);
          mv.visitInsn(LXOR);
        }
        mv.visitInsn(LASTORE);
      }
    }
    else {
      // No flags to return
      mv.visitFieldInsn(GETSTATIC, Utils.RUNTIME_UTILS_INTERNAL, "EMPTY_LONG_ARR", Utils.LONG_ARR_INTERNAL);
    }

    mv.visitInsn(ARETURN);

    mv.visitMaxs(0, 0);
    mv.visitEnd();
  }

  private JactlType getField(String fieldName) {
    return classDescriptor.getField(fieldName);
  }

  private boolean isMandatory(String fieldName) {
    return classDescriptor.getAllMandatoryFields().containsKey(fieldName);
  }

  private void readJsonField(MethodVisitor mv, JactlType type, String fieldName, Label ERROR, int DECODER_SLOT, int TMP_OBJ, int ARR_SLOTS) {
    String typeName = type.getType().toString().charAt(0) + type.getType().toString().toLowerCase().substring(1);
    switch (type.getType()) {
      case BOOLEAN: case BYTE: case INT: case LONG: case DOUBLE: case DECIMAL: case STRING: case MAP: case LIST: case ANY:
        mv.visitVarInsn(ALOAD, DECODER_SLOT);
        mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL,
                           type.is(ANY) ? "_decode" : "get" + typeName,
                           Type.getMethodDescriptor(type.descriptorType()), false);
        break;
      case INSTANCE:
        if (type.isHostClass()) {
          mv.visitVarInsn(ALOAD, DECODER_SLOT);
          Utils.loadConst(mv, "Field " + fieldName + ": fromJson() not available for host class " + type.getJavaClass().getName(), context);
          mv.visitMethodInsn(INVOKEVIRTUAL, JSON_DECODER_INTERNAL, "error", Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.STRING_TYPE), false);
          mv.visitInsn(ACONST_NULL);
          mv.visitInsn(ARETURN);
          break;
        }
        if (type.isRegisteredType()) {
          // if fromJson() registered...
          String     fullClassName = type.getJactlClassDescriptor().getJavaPackagedName();
          JactlClass jactlClass    = context.getRegisteredClasses().getJactlClass(fullClassName);
          if (jactlClass != null && jactlClass.jsonDecoder != null) {
            // Invoke the registered BiFunction for encoding, passing it jsonEncoder,fieldValue
            String internalHelperName = jactlClass.helperClassName.replaceAll("\\.", "/");
            mv.visitFieldInsn(GETSTATIC, internalHelperName, Utils.JACTL_FROM_JSON_HANDLER, Utils.FUNCTION_DESCRIPTOR);
            mv.visitVarInsn(ALOAD, DECODER_SLOT);
            // Invoke Function.apply()
            mv.visitMethodInsn(INVOKEINTERFACE, Utils.FUNCTION_INTERNAL, "apply", Type.getMethodDescriptor(Utils.OBJECT_TYPE, Utils.OBJECT_TYPE), true);
            Utils.checkCast(mv, type);
          }
          else {
            mv.visitVarInsn(ALOAD, DECODER_SLOT);
            Utils.loadConst(mv, "Field " + fieldName + ": fromJson() not available for registered type " + fullClassName, context);
            mv.visitMethodInsn(INVOKEVIRTUAL, JSON_DECODER_INTERNAL, "error", Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.STRING_TYPE), false);
            mv.visitInsn(ACONST_NULL);
            mv.visitInsn(ARETURN);
          }
          break;
        }

        mv.visitVarInsn(ALOAD, DECODER_SLOT);
        mv.visitTypeInsn(NEW, type.getInternalName());
        mv.visitInsn(DUP);
        mv.visitMethodInsn(INVOKESPECIAL, type.getInternalName(), "<init>", "()V", false);
        mv.visitInsn(DUP);
        mv.visitVarInsn(ASTORE, TMP_OBJ);
        mv.visitInsn(SWAP);
        mv.visitMethodInsn(INVOKEINTERFACE, Utils.JACTL_OBJECT_INTERNAL, Utils.JACTL_READ_JSON,
                           Type.getMethodDescriptor(Utils.LONG_ARR_TYPE,
                                                    Utils.JSON_DECODER_TYPE),
                           true);
        mv.visitInsn(DUP);
        Label NULL_CHILD = new Label();
        mv.visitJumpInsn(IFNULL, NULL_CHILD);
        mv.visitVarInsn(ALOAD, TMP_OBJ);
        mv.visitInsn(SWAP);
        boolean async = type.getJactlClassDescriptor().getMethod(Utils.JACTL_INIT_MISSING).isAsync();
        // Note we don't actually support async behaviour (it will be detected in JsonDecoder.decodeJactlObj())
        // but we need to pass in a null continuation just in case. If a Continuation is thrown it will be
        // converted into a RuntimeError.
        if (async) {
          mv.visitInsn(ACONST_NULL);
          mv.visitInsn(SWAP);
        }
        mv.visitMethodInsn(INVOKEVIRTUAL, type.getInternalName(), Utils.JACTL_INIT_MISSING,
                           async ? Type.getMethodDescriptor(type.descriptorType(), Utils.CONTINUATION_TYPE, Utils.LONG_ARR_TYPE)
                                 : Type.getMethodDescriptor(type.descriptorType(), Utils.LONG_ARR_TYPE),
                           false);
NULL_CHILD: mv.visitLabel(NULL_CHILD);
        Utils.checkCast(mv, type);
        break;
      case ARRAY:
        readJsonArray(mv, type, fieldName, ERROR, DECODER_SLOT, TMP_OBJ, ARR_SLOTS);
        break;
      case FUNCTION:
        mv.visitVarInsn(ALOAD, DECODER_SLOT);
        Utils.loadConst(mv, "Field " + fieldName + " of type function/closure cannot be instantiated from json", context);
        mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL, "error",
                           Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.STRING_TYPE), false);
        mv.visitInsn(ACONST_NULL);
        break;
      default:
        throw new IllegalStateException("Internal error: invalid type for a field: " + type.getType());
    }
  }

  private void readJsonArray(MethodVisitor mv, JactlType type, String fieldName, Label ERROR, int DECODER_SLOT, int TMP_OBJ, int ARR_SLOTS) {
    final int INITIAL_ARR_SIZE = 16;
    final int ARR_SLOT = ARR_SLOTS;
    final int ARR_IDX  = ARR_SLOTS + 1;

    Label BRACKET = new Label();
    Label FINISH_LIST = new Label();
    Label END_LOOP    = new Label();

    mv.visitVarInsn(ALOAD, DECODER_SLOT);
    Utils.loadConst(mv, '[', context);
    mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL, "expectOrNull", Type.getMethodDescriptor(Utils.BOOLEAN_TYPE, Utils.CHAR_TYPE), false);
    mv.visitJumpInsn(IFNE, BRACKET);
    // Was null so return null value
    mv.visitInsn(ACONST_NULL);
    mv.visitJumpInsn(GOTO, FINISH_LIST);

BRACKET: mv.visitLabel(BRACKET);
    Utils.loadConst(mv, INITIAL_ARR_SIZE, context);
    Utils.newArray(mv, type, 1);
    mv.visitVarInsn(ASTORE, ARR_SLOT);
    Utils.loadConst(mv, 0, context);
    mv.visitVarInsn(ISTORE, ARR_IDX);

    Label LOOP        = new Label();
    Label READ_FIELD  = new Label();
    Label FIRST_FIELD = new Label();
    Label NOT_END     = new Label();
LOOP: mv.visitLabel(LOOP);
    mv.visitVarInsn(ALOAD, DECODER_SLOT);
    mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL, "skipWhitespace", Type.getMethodDescriptor(Utils.CHAR_TYPE), false);
    mv.visitInsn(DUP);
    Utils.loadConst(mv, ']', context);
    mv.visitJumpInsn(IF_ICMPNE, NOT_END);
    mv.visitInsn(POP);
    mv.visitVarInsn(ALOAD, DECODER_SLOT);
    mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL, "nextChar", Type.getMethodDescriptor(Utils.CHAR_TYPE), false);
    mv.visitInsn(POP);
    mv.visitJumpInsn(GOTO, END_LOOP);

NOT_END: mv.visitLabel(NOT_END);
    mv.visitVarInsn(ILOAD, ARR_IDX);
    mv.visitJumpInsn(IFEQ, FIRST_FIELD);
    mv.visitInsn(DUP);
    Utils.loadConst(mv, ',', context);
    mv.visitJumpInsn(IF_ICMPEQ, READ_FIELD);
    Utils.loadConst(mv, "Expecting ',' or ']' but got ", context);
    mv.visitVarInsn(ALOAD, DECODER_SLOT);
    mv.visitInsn(DUP_X2);
    mv.visitInsn(POP);
    mv.visitInsn(SWAP);
    mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL, "error",
                       Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.STRING_TYPE, Utils.CHAR_TYPE), false);
    mv.visitInsn(ACONST_NULL);
    mv.visitInsn(ATHROW);

READ_FIELD: mv.visitLabel(READ_FIELD);
    mv.visitInsn(POP);
    mv.visitVarInsn(ALOAD, DECODER_SLOT);
    mv.visitMethodInsn(INVOKEVIRTUAL, Utils.JSON_DECODER_INTERNAL, "nextChar", Type.getMethodDescriptor(Utils.CHAR_TYPE), false);

FIRST_FIELD: mv.visitLabel(FIRST_FIELD);
    mv.visitInsn(POP);
    // Check if array is big enough
    Label BIG_ENOUGH = new Label();
    mv.visitVarInsn(ILOAD, ARR_IDX);
    mv.visitVarInsn(ALOAD, ARR_SLOT);
    mv.visitInsn(ARRAYLENGTH);
    mv.visitJumpInsn(IF_ICMPLT, BIG_ENOUGH);

    // Grow array by doubling in size
    mv.visitVarInsn(ILOAD, ARR_IDX);
    Utils.loadConst(mv, 2, context);
    mv.visitInsn(IMUL);

    Runnable copyArray = () -> {
      // Expect on stack: ...arraySize
      Utils.newArray(mv, type, 1);
      mv.visitVarInsn(ALOAD, ARR_SLOT);
      mv.visitInsn(SWAP);
      mv.visitInsn(DUP);
      mv.visitVarInsn(ASTORE, ARR_SLOT);
      Utils.loadConst(mv, 0, context);
      mv.visitInsn(SWAP);
      Utils.loadConst(mv, 0, context);
      mv.visitVarInsn(ILOAD, ARR_IDX);
      mv.visitMethodInsn(INVOKESTATIC, "java/lang/System", "arraycopy", "(Ljava/lang/Object;ILjava/lang/Object;II)V", false);
    };
    copyArray.run();

BIG_ENOUGH: mv.visitLabel(BIG_ENOUGH);
    mv.visitVarInsn(ALOAD, ARR_SLOT);
    mv.visitVarInsn(ILOAD, ARR_IDX);
    readJsonField(mv, type.getArrayElemType(), fieldName, ERROR, DECODER_SLOT, TMP_OBJ, ARR_SLOTS + 2);
    Utils.storeArrayElement(mv, type.getArrayElemType());
    mv.visitIincInsn(ARR_IDX, 1);
    mv.visitJumpInsn(GOTO, LOOP);

END_LOOP: mv.visitLabel(END_LOOP);
    Label NO_COPY_NEEDED = new Label();
    // Copy array into one of exact size needed
    mv.visitVarInsn(ILOAD, ARR_IDX);
    mv.visitVarInsn(ALOAD, ARR_SLOT);
    mv.visitInsn(ARRAYLENGTH);
    mv.visitJumpInsn(IF_ICMPEQ, NO_COPY_NEEDED);
    mv.visitVarInsn(ILOAD, ARR_IDX);
    copyArray.run();

NO_COPY_NEEDED: mv.visitLabel(NO_COPY_NEEDED);
    mv.visitVarInsn(ALOAD, ARR_SLOT);

FINISH_LIST: mv.visitLabel(FINISH_LIST);
  }

  private static final int VERSION = 1;

  protected void compileCheckpointFunction() {
    final int THIS_SLOT         = 0;
    final int CHECKPOINTER_SLOT = 1;
    MethodVisitor mv = cv.visitMethod(ACC_PUBLIC, Utils.JACTL_CHECKPOINT_FN, Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.CHECKPOINTER_TYPE),
                                      null, null);
    mv.visitCode();
    mv.visitVarInsn(ALOAD, CHECKPOINTER_SLOT);
    Utils.loadConst(mv, INSTANCE.getType().ordinal(), context);
    mv.visitMethodInsn(INVOKEVIRTUAL, "io/jactl/runtime/Checkpointer", Checkpointer.WRITE_CINT, "(I)V", false);
    mv.visitVarInsn(ALOAD, CHECKPOINTER_SLOT);
    Utils.loadConst(mv, internalName, context);
    mv.visitMethodInsn(INVOKEVIRTUAL, "io/jactl/runtime/Checkpointer", "writeClassName", "(Ljava/lang/String;)V", false);
    mv.visitVarInsn(ALOAD, CHECKPOINTER_SLOT);
    Utils.loadConst(mv, VERSION, context);
    mv.visitMethodInsn(INVOKEVIRTUAL, "io/jactl/runtime/Checkpointer", Checkpointer.WRITE_CINT, "(I)V", false);

    if (classDecl.isScriptClass()) {
      // Save globals field
      mv.visitVarInsn(ALOAD, CHECKPOINTER_SLOT);
      mv.visitVarInsn(ALOAD, THIS_SLOT);
      mv.visitFieldInsn(GETFIELD, internalName, Utils.JACTL_GLOBALS_NAME, MAP.descriptor());
      mv.visitMethodInsn(INVOKEVIRTUAL, "io/jactl/runtime/Checkpointer", "writeObject", "(Ljava/lang/Object;)V", false);
    }

    if (internalBaseName != null) {
      mv.visitVarInsn(ALOAD, THIS_SLOT);
      mv.visitVarInsn(ALOAD, CHECKPOINTER_SLOT);
      mv.visitMethodInsn(INVOKESPECIAL, internalBaseName, JACTL_PREFIX + "checkpoint", "(Lio/jactl/runtime/Checkpointer;)V", false);
    }

    for (Stmt.VarDecl f : classDecl.fields) {
      if (!f.declExpr.isConstVar) {
        mv.visitVarInsn(ALOAD, CHECKPOINTER_SLOT);
        mv.visitVarInsn(ALOAD, THIS_SLOT);
        mv.visitFieldInsn(GETFIELD, internalName, f.name.getStringValue(), f.declExpr.type.descriptor());
        BiConsumer<String, String> writer = (name, type) -> mv.visitMethodInsn(INVOKEVIRTUAL, "io/jactl/runtime/Checkpointer", name, "(" + type + ")V", false);
        switch (f.declExpr.type.getType()) {
          case BOOLEAN: writer.accept("writeBoolean", "Z");                      break;
          case BYTE:    writer.accept("writeByte", "B");                         break;
          case INT:     writer.accept(Checkpointer.WRITE_CINT, "I");                break;
          case LONG:    writer.accept(Checkpointer.WRITE_CLONG, "J");               break;
          case DOUBLE:  writer.accept("writeDouble", "D");                       break;
          case DECIMAL: writer.accept("writeDecimal", "Ljava/math/BigDecimal;"); break;
          default:      writer.accept("writeObject", "Ljava/lang/Object;");      break;
        }
      }
    }

    mv.visitInsn(RETURN);

    mv.visitMaxs(0, 0);
    mv.visitEnd();
  }

  protected void compileRestoreFunction() {
    final int THIS_SLOT         = 0;
    final int RESTORER_SLOT     = 1;
    MethodVisitor mv = cv.visitMethod(ACC_PUBLIC, Utils.JACTL_RESTORE_FN, Type.getMethodDescriptor(Utils.VOID_TYPE, Utils.RESTORER_TYPE),
                                      null, null);
    BiConsumer<String, Class> invoke = (method,type) -> mv.visitMethodInsn(INVOKEVIRTUAL, Utils.RESTORER_INTERNAL, method,
                                                                           Type.getMethodDescriptor(Utils.VOID_TYPE, Type.getType(type)),
                                                                           false);
    mv.visitCode();
    mv.visitVarInsn(ALOAD, RESTORER_SLOT);
    mv.visitMethodInsn(INVOKEVIRTUAL, "io/jactl/runtime/Restorer", "skipType", "()V", false);
    mv.visitVarInsn(ALOAD, RESTORER_SLOT);
    Utils.loadConst(mv, VERSION, context);
    Utils.loadConst(mv, "Bad version", context);
    mv.visitMethodInsn(INVOKEVIRTUAL, "io/jactl/runtime/Restorer", Restorer.EXPECT_CINT, "(ILjava/lang/String;)V", false);

    BiConsumer<String,String> reader = (name, type) -> mv.visitMethodInsn(INVOKEVIRTUAL, "io/jactl/runtime/Restorer", name, "()" + type, false);

    if (classDecl.isScriptClass()) {
      // Restore globals
      mv.visitVarInsn(ALOAD, THIS_SLOT);
      mv.visitVarInsn(ALOAD, RESTORER_SLOT);
      reader.accept("readObject", "Ljava/lang/Object;");
      Utils.checkCast(mv, MAP);
      mv.visitFieldInsn(PUTFIELD, internalName, Utils.JACTL_GLOBALS_NAME, MAP.descriptor());
    }

    if (internalBaseName != null) {
      mv.visitVarInsn(ALOAD, THIS_SLOT);
      mv.visitVarInsn(ALOAD, RESTORER_SLOT);
      mv.visitMethodInsn(INVOKESPECIAL, internalBaseName, JACTL_PREFIX + "restore", "(Lio/jactl/runtime/Restorer;)V", false);
    }

    for (Stmt.VarDecl f : classDecl.fields) {
      if (!f.declExpr.isConstVar) {
        mv.visitVarInsn(ALOAD, THIS_SLOT);
        mv.visitVarInsn(ALOAD, RESTORER_SLOT);
        switch (f.declExpr.type.getType()) {
          case BOOLEAN: reader.accept("readBoolean", "Z");                      break;
          case BYTE:    reader.accept("readByte", "B");                         break;
          case INT:     reader.accept(Restorer.READ_CINT, "I");                    break;
          case LONG:    reader.accept(Restorer.READ_CLONG, "J");                   break;
          case DOUBLE:  reader.accept("readDouble", "D");                       break;
          case DECIMAL: reader.accept("readDecimal", "Ljava/math/BigDecimal;"); break;
          default:
            reader.accept("readObject", "Ljava/lang/Object;");
            Utils.checkCast(mv, f.declExpr.type);
            break;
        }
        mv.visitFieldInsn(PUTFIELD, internalName, f.name.getStringValue(), f.declExpr.type.descriptor());
      }
    }

    mv.visitInsn(RETURN);

    mv.visitMaxs(0, 0);
    mv.visitEnd();
  }

  /**
   * Compile two initNoAsync methods:
   * <ul>
   *   <li>
   *     Version that initialises an instance created via auto-creation
   *     (e.g. x.y.z = ...). Needs to make sure that no Continuation is thrown and needs to
   *      make sure that there are no mandatory fields for this class (or parent class).
   *   </li>
   *   <li>
   *     Version used for assignment of maps to instance types where type only known at runtime.
   *   </li>
   * </ul>
   */
  private void compileInitNoAsync() {
    compileInitNoAsyncAutoCreation();
    compileInitNoAsyncAssignment();
  }
  
  private void compileInitNoAsyncAutoCreation() {
    final int THIS_SLOT         = 0;
    final int SOURCE_SLOT       = 1;
    final int OFFSET_SLOT       = 2;

    MethodVisitor mv = cv.visitMethod(ACC_PUBLIC, Utils.JACTL_INIT_NOASYNC,
                                      Type.getMethodDescriptor(classType, Utils.STRING_TYPE, Utils.INT_TYPE),
                                      null, null);

    mv.visitCode();

    Consumer<String> error = msg -> {
      mv.visitTypeInsn(NEW, NULL_ERROR_INTERNAL);
      mv.visitInsn(DUP);
      Utils.loadConst(mv, msg, context);
      mv.visitVarInsn(ALOAD, SOURCE_SLOT);
      mv.visitVarInsn(ILOAD, OFFSET_SLOT);
      mv.visitMethodInsn(INVOKESPECIAL, "io/jactl/runtime/NullError", "<init>", "(Ljava/lang/String;Ljava/lang/String;I)V", false);
      mv.visitInsn(ATHROW);
    };

    if (!classDescriptor.getAllMandatoryFields().isEmpty()) {
      error.accept("Cannot auto-create: type " + classDescriptor.getPrettyName() + " has mandatory field(s) " + String.join(", ", classDescriptor.getAllMandatoryFields().keySet()));
    }
    else if (classDescriptor.getInitMethod().isAsync()) {
      error.accept("Cannot auto-create: type " + classDescriptor.getPrettyName() + " has async field initialisers");
    }
    else if (classDescriptor.allFieldsAreDefaults()) {
      // If we all fields are just default values then we have nothing to do
      mv.visitVarInsn(ALOAD, THIS_SLOT);
      mv.visitInsn(ARETURN);
    }
    else {
      // NOTE: since we are invoking our init wrapper we will also initialise fields in our base class
      mv.visitVarInsn(ALOAD, THIS_SLOT);
      mv.visitInsn(ACONST_NULL);      // Continuation
      mv.visitVarInsn(ALOAD, SOURCE_SLOT);
      mv.visitVarInsn(ILOAD, OFFSET_SLOT);
      mv.visitInsn(ACONST_NULL);
      mv.visitMethodInsn(INVOKEVIRTUAL, internalName, Utils.JACTL_INIT_WRAPPER,
                         Type.getMethodDescriptor(Utils.OBJECT_TYPE,
                                                  Utils.CONTINUATION_TYPE, Utils.STRING_TYPE,
                                                  Utils.INT_TYPE, Utils.OBJECT_ARR_TYPE),
                         false);
      mv.visitTypeInsn(CHECKCAST, internalName);
      mv.visitInsn(ARETURN);
    }

    mv.visitMaxs(0, 0);
    mv.visitEnd();
  }
  
  private void compileInitNoAsyncAssignment() {
    final int THIS_SLOT         = 0;
    final int SOURCE_SLOT       = 1;
    final int OFFSET_SLOT       = 2;
    final int OBJ_ARR_SLOT      = 3;

    MethodVisitor mv = cv.visitMethod(ACC_PUBLIC, Utils.JACTL_INIT_NOASYNC,
                                      Type.getMethodDescriptor(JACTL_OBJECT_TYPE, Utils.STRING_TYPE, Utils.INT_TYPE, Utils.OBJECT_ARR_TYPE),
                                      null, null);

    mv.visitCode();

    Consumer<String> error = msg -> {
      mv.visitTypeInsn(NEW, RUNTIME_ERROR_INTERNAL);
      mv.visitInsn(DUP);
      Utils.loadConst(mv, msg, context);
      mv.visitVarInsn(ALOAD, SOURCE_SLOT);
      mv.visitVarInsn(ILOAD, OFFSET_SLOT);
      mv.visitMethodInsn(INVOKESPECIAL, "io/jactl/runtime/RuntimeError", "<init>", "(Ljava/lang/String;Ljava/lang/String;I)V", false);
      mv.visitInsn(ATHROW);
    };

    if (classDescriptor.getInitMethod().isAsync()) {
      error.accept("Cannot convert Map to instance in this context as class " + classDescriptor.getPrettyName() + " has async field initialisers");
    }
    else {
      mv.visitVarInsn(ALOAD, THIS_SLOT);
      mv.visitInsn(ACONST_NULL);
      mv.visitVarInsn(ALOAD, SOURCE_SLOT);
      mv.visitVarInsn(ILOAD, OFFSET_SLOT);
      mv.visitVarInsn(ALOAD, OBJ_ARR_SLOT);
      mv.visitMethodInsn(INVOKEVIRTUAL, internalName, Utils.JACTL_INIT_WRAPPER,
                         Type.getMethodDescriptor(Utils.OBJECT_TYPE,
                                                  Utils.CONTINUATION_TYPE, Utils.STRING_TYPE,
                                                  Utils.INT_TYPE, Utils.OBJECT_ARR_TYPE),
                         false);
      mv.visitInsn(ARETURN);
    }

    mv.visitMaxs(0, 0);
    mv.visitEnd();
  }

  private JactlType loadConstant(Object obj) {
    if (obj instanceof List) {
      List list = (List)obj;
      String listClassName = Utils.JACTL_LIST_INTERNAL;
      classInit.visitTypeInsn(NEW, listClassName);
      classInit.visitInsn(DUP);
      classInit.visitMethodInsn(INVOKESPECIAL, listClassName, "<init>", "()V", false);
      list.forEach(elem -> {
        classInit.visitInsn(DUP);
        loadConstant(elem);
        Utils.box(classInit, context.typeOf(elem));
        classInit.visitMethodInsn(INVOKEINTERFACE, "java/util/List", "add", "(Ljava/lang/Object;)Z", true);
        classInit.visitInsn(POP);   // don't need result of add
      });
      classInit.visitMethodInsn(INVOKESTATIC, "java/util/Collections", "unmodifiableList", "(Ljava/util/List;)Ljava/util/List;", false);
      return LIST;
    }
    if (obj instanceof Map) {
      Map map = (Map)obj;
      String mapClassName = Utils.JACTL_MAP_INTERNAL;
      classInit.visitTypeInsn(NEW, mapClassName);
      classInit.visitInsn(DUP);
      classInit.visitMethodInsn(INVOKESPECIAL, mapClassName, "<init>", "()V", false);
      map.forEach((key,value) -> {
        classInit.visitInsn(DUP);
        loadConstant(key);
        Utils.box(classInit, context.typeOf(key));
        loadConstant(value);
        Utils.box(classInit, context.typeOf(value));
        classInit.visitMethodInsn(INVOKEINTERFACE, "java/util/Map", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", true);
        classInit.visitInsn(POP);   // don't need result of put
      });
      classInit.visitMethodInsn(INVOKESTATIC, "java/util/Collections", "unmodifiableMap", "(Ljava/util/Map;)Ljava/util/Map;", false);
      return MAP;
    }
    if (obj != null && obj.getClass().isArray()) {
      int arrLen = Array.getLength(obj);
      Utils.loadConst(classInit, arrLen, context);
      Class<?> elemClass = obj.getClass().getComponentType();
      JactlType elemType = context.typeFromClass(elemClass).unboxed();
      Utils.newArray(classInit, JactlType.arrayOf(elemType), 1);
      for (int i = 0; i < arrLen; i++) {
        classInit.visitInsn(DUP);
        Utils.loadConst(classInit, i, context);
        JactlType type = loadConstant(Array.get(obj, i));
        if (elemType.isRef()) {
          Utils.box(classInit,type); 
        }
        Utils.storeArrayElement(classInit, elemType);
      }
      return JactlType.arrayOf(elemType);
    }
    // Must be a simple value
    return Utils.loadConst(classInit, obj, context);
  }
}
