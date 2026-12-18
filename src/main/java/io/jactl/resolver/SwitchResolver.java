package io.jactl.resolver;

import io.jactl.*;
import io.jactl.runtime.ClassDescriptor;
import io.jactl.runtime.JactlClassDescriptor;
import io.jactl.runtime.RuntimeUtils;

import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static io.jactl.JactlType.*;
import static io.jactl.JactlType.BYTE;
import static io.jactl.JactlType.CLASS;
import static io.jactl.JactlType.INT;
import static io.jactl.JactlType.STRING;
import static io.jactl.TokenType.*;

public class SwitchResolver {

  public static JactlType visitSwitch(Resolver resolver, Expr.Switch expr) {
    resolver.resolve(expr.subject);

    // Verify that the only non-literals are identifiers (for capture vars) or '_' or '*'
    // and create VarDecl expressions for first use of each identifier.
    expr.cases.forEach(c -> c.patterns = validateSwitchPatterns(resolver, c.patterns));

    JactlType    subjectType = expr.subject.type;
    Stmt.VarDecl itVar       = resolver.createVarDecl(expr.matchToken, Utils.IT_VAR, subjectType, expr.subject);
    expr.itVar = itVar.declExpr;
    // Block to hold our it var
    Stmt.Block block = new Stmt.Block(expr.location, null);
    expr.block = block;
    block.stmts = new Stmt.Stmts(expr.matchToken);
    block.stmts.stmts.add(itVar);
    // Create a statement wrapper for each case in the match so we can resolve them
    expr.cases.forEach(c -> {
      // Create a block in case we have regex/destructured capture vars
      Token location = c.patterns.get(0).first.location;
      c.block = new Stmt.Block(location, null);
      c.block.stmts = new Stmt.Stmts(location);
      c.block.stmts.stmts.add(new Stmt.ExprStmt(location, c));
      block.stmts.stmts.add(c.block);
    });
    if (expr.defaultCase != null) {
      block.stmts.stmts.add(new Stmt.ExprStmt(expr.defaultCase.location, expr.defaultCase));
    }
    resolver.resolve(block);

    // If we have no errors then do some more checks
    if (resolver.getErrors().isEmpty()) {
      expr.cases.forEach(c -> c.patterns.forEach(pat -> isCompatible(resolver, subjectType, pat.first)));
      
      // Check that if there is a pattern covering all cases that there are no subsequent patterns and no default
      Set<JactlType> coveredTypes = new HashSet<>();
      Set<Expr> erroredExprs = new HashSet<>();
      expr.cases.forEach(c -> c.patterns.forEach(pair -> {
        Expr      pattern = pair.first;
        Expr      ifCond  = pair.second;
        JactlType type    = coveringType(pattern);
        for (JactlType ct : coveredTypes) {
          if (ct.is(ANY) || ct.equals(subjectType) || ct.equals(pattern.type) || ct.isAssignableFrom(pattern.type) || (type != null && ct.isAssignableFrom(type))) {
            if (!ct.is(ANY) && (pattern.isNull() || type != null && type.is(ANY) && (expr.subject.couldBeNull || expr.subject instanceof Expr.Identifier && !expr.subject.type.isPrimitive()))) {
              continue;
            }
            resolver.error("Switch pattern will never be evaluated (covered by a previous pattern)", pattern.location);
            erroredExprs.add(pair.first);
            break;
          }
        }
        if (type != null && ifCond == null) {
          coveredTypes.add(type);
        }
      }));
      if (expr.defaultCase != null) {
        boolean coveredIsAnyOrIsAssignable = false;
        for (JactlType ct : coveredTypes) {
          if (ct.is(ANY) || ct.equals(subjectType) || ct.isAssignableFrom(subjectType)) {
            coveredIsAnyOrIsAssignable = true;
            break;
          }
        }
        if (coveredIsAnyOrIsAssignable) {
          if (expr.isForStatement) {
            if (!expr.subject.couldBeNull) {
              // In for loop we just remove the redundant default case (which was to throw an error if no match found)
              expr.defaultCase = null;
            }
          }
          else {
            if (!expr.subject.couldBeNull && !(expr.subject instanceof Expr.Identifier && !expr.subject.type.isPrimitive())) {
              resolver.error("Default case is never applicable due to switch case that matches all input", expr.defaultCase.location);
            }
          }
        }
      }
      List<Expr> list = new ArrayList<>();
      for (Expr.SwitchCase c : expr.cases) {
        for (Pair<Expr, Expr> pair : c.patterns) {
          if (pair.second == null) {
            Expr first = pair.first;
            list.add(first);
          }
        }
      }
      validateNotCovered(resolver, list, erroredExprs);
    }
    
    if (expr.defaultCase == null) {
      expr.defaultCase = new Expr.Literal(new Token(NULL, expr.location));
      resolver.resolve(expr.defaultCase);
    }

    // Find common type for all results (including default case)
    return expr.type = Stream.concat(expr.cases.stream().map(c -> c.result.type), Stream.of(expr.defaultCase.type))
                             .reduce(JactlType::commonSuperType)
                             .orElse(null);
  }

  private static JactlType coveringType(Expr pattern) {
    if (pattern instanceof Expr.TypeExpr) {
      return ((Expr.TypeExpr) pattern).typeVal;
    }
    if ((pattern instanceof Expr.Identifier)) {
      Expr.Identifier identifier = (Expr.Identifier) pattern;
      if (identifier.identifier.is(UNDERSCORE) || identifier.varDecl.isBindingVar) {
        return pattern.type;
      }
    }
    if (pattern instanceof Expr.VarDecl) {
      return pattern.type;
    }
    return null;
  }

  public static boolean isCompatible(Resolver resolver, JactlType subjectType, Expr pat) {
    return isCompatible(resolver, null, subjectType, pat);
  }

  public static boolean isCompatible(Resolver resolver, JactlType parentType, JactlType subjectType, Expr pat) {
    if (!doIsCompatible(resolver, parentType, subjectType, pat)) {
      resolver.error("Type " + subjectType + " can never match pattern type " + pat.patternType() + (pat.isConst ? " with value " + pat.constValue : ""), pat.location);
      return false;
    }
    return true;
  }

  public static boolean doIsCompatible(Resolver resolver, JactlType parentType, JactlType subjectType, Expr pat) {
    JactlType patType = pat.patternType();
    if (subjectType.is(ANY) || patType.is(ANY)) {
      return true;
    }
    if (pat instanceof Expr.RegexMatch) {
      return subjectType.is(STRING);
    }
    if (pat.isTypePattern()) {
      if (pat.isStar() && parentType != null && parentType.is(ARRAY,JactlType.LIST,ANY)) {
        return true;
      }
      if (subjectType.is(INSTANCE) && patType.is(INSTANCE)) {
        return subjectType.isConvertibleTo(patType, true) || patType.isConvertibleTo(subjectType, true);
      }
      return subjectType.isBoxedOrUnboxed(patType);
    }
    if (subjectType.isNumeric() && !patType.isNumeric() || patType.isNumeric() && !subjectType.isNumeric()) {
      return false;
    }
    if (subjectType.isNumeric() && patType.isNumeric()) {
      return subjectType.boxed().is(patType.boxed());
    }
    if (subjectType.is(ARRAY)) {
      if (!(pat instanceof Expr.ListLiteral)) { return false; }
      for (Expr subPat : ((Expr.ListLiteral) pat).exprs) {
        if (!isCompatible(resolver, subjectType, subjectType.getArrayElemType(), subPat)) {
          return false;
        }
      }
      return true;
    }
    return subjectType.isConvertibleTo(patType, true);
  }

  private static void validateNotCovered(Resolver resolver, List<Expr> patterns, Set<Expr> erroredExprs) {
    // For each pattern after the first one check there are no previous ones that are a superset
    // of the current pattern
   OUTER: 
    for (int i = 1; i < patterns.size(); i++) {
      Expr pattern = patterns.get(i);
      for (int j = 0; j < i; j++) {
        if (covers(patterns.get(j), pattern) && !erroredExprs.contains(pattern)) {
          resolver.error("Switch pattern will never be evaluated (covered by a previous pattern)", pattern.location);
          erroredExprs.add(pattern);
          continue OUTER;
        }
      }
    }
  }

  private static boolean isUnderscore(Expr e) { return e instanceof Expr.Identifier && ((Expr.Identifier)e).identifier.is(UNDERSCORE); }

  private static boolean covers(Expr pattern1, Expr pattern2) {
    return covers(pattern1, pattern2, new HashMap<>());
  }

  private static boolean covers(Expr pattern1, Expr pattern2, Map<String,Expr> bindings) {
    if (pattern1.isStar())      { return true; }
    if (pattern2.isStar())      { return false; }
    if (isUnderscore(pattern1)) { return true; }
    if (pattern1 instanceof Expr.TypeExpr || pattern1 instanceof Expr.VarDecl) {
      JactlType t1 = pattern1 instanceof Expr.TypeExpr ? ((Expr.TypeExpr) pattern1).typeVal : pattern1.type;
      JactlType t2 = pattern2.patternType();
      if (pattern1 instanceof Expr.VarDecl) {
        bindings.put(((Expr.VarDecl) pattern1).name.getStringValue(), pattern2);
      }
      return t1.is(ANY) || t1.equals(t2) || t1.isAssignableFrom(t2);
    }
    if (pattern1.isLiteral() && pattern1.isConst && pattern2.isLiteral() && pattern2.isConst) {
      return RuntimeUtils.switchEquals(pattern1.constValue, pattern2.constValue);
    }
    if (pattern1 instanceof Expr.ExprString || pattern2 instanceof Expr.ExprString) {
      return false;
    }
    // We have either List/Map/Constructor pattern or Identifier
    if (pattern1 instanceof Expr.ListLiteral) {
      if (!(pattern2 instanceof Expr.ListLiteral))           { return false; }
      List<Expr> l1 = ((Expr.ListLiteral) pattern1).exprs;
      List<Expr> l2 = ((Expr.ListLiteral) pattern2).exprs;
      boolean l1HasStar = false;
      for (Expr expr : l1) {
        if (expr.isStar()) {
          l1HasStar = true;
          break;
        }
      }
      if (l1.size() - (l1HasStar ? 1 : 0) > l2.size())   { return false; }
      if (l2.size() > l1.size() && !l1HasStar)           { return false; }
      for (int i = 0, star = 0; i < l1.size(); i++) {
        Expr e1    = l1.get(i);
        if (e1.isStar()) {
          star++;
          continue;
        }
        int  e2Idx = star > 0 ? i - l1.size() + l2.size() : i;
        Expr e2    = l2.get(e2Idx);
        if (!covers(e1,e2,bindings))                      { return false; }
      }
      return true;
    }
    if (pattern1 instanceof Expr.MapLiteral) {
      if (!(pattern2 instanceof Expr.MapLiteral))                   { return false; }
      List<Pair<Expr,Expr>> entries1 = ((Expr.MapLiteral) pattern1).entries;
      List<Pair<Expr,Expr>> entries2 = ((Expr.MapLiteral) pattern2).entries;
      boolean l1HasStar = false;
      for (Pair<Expr, Expr> exprExprPair : entries1) {
        if (exprExprPair.first.isStar()) {
          l1HasStar = true;
          break;
        }
      }
      if (entries1.size() - (l1HasStar ? 1 : 0) > entries2.size())   { return false; }
      if (entries2.size() > entries1.size() && !l1HasStar)           { return false; }
      Map<String, Expr> m1 = new LinkedHashMap<>();
      for (Pair<Expr, Expr> exprExprPair : entries1) {
        if (!exprExprPair.first.isStar()) {
          if (m1.put(((Expr.Literal) exprExprPair.first).value.getStringValue(), exprExprPair.second) != null) {
            throw new IllegalStateException("Duplicate key");
          }
        }
      }
      Map<String, Expr> m2 = new LinkedHashMap<>();
      for (Pair<Expr, Expr> p : entries2) {
        if (m2.put(((Expr.Literal) p.first).value.getStringValue(), p.second) != null) {
          throw new IllegalStateException("Duplicate key");
        }
      }
      for (String k : m1.keySet()) {
        if (!m2.containsKey(k) || !covers(m1.get(k), m2.get(k), bindings)) {
          return false;
        }
      }
      return true;
    }
    if (pattern1 instanceof Expr.ConstructorPattern) {
      if (!(pattern2 instanceof Expr.ConstructorPattern))                      { return false; }
      if (!pattern1.patternType().isAssignableFrom(pattern2.patternType()))    { return false; }
      Map<String, Expr> keyMap1 = ((Expr.MapLiteral)((Expr.ConstructorPattern)pattern1).args).literalKeyMap;
      Map<String, Expr> keyMap2 = ((Expr.MapLiteral)((Expr.ConstructorPattern)pattern2).args).literalKeyMap;
      if (!keyMap1.keySet().equals(keyMap2.keySet()))                          { return false; }
      for (String k : keyMap1.keySet()) {
        if (!keyMap2.containsKey(k) || !covers(keyMap1.get(k), keyMap2.get(k), bindings)) {
          return false;
        }
      }
      return true;
    }
    if (pattern1 instanceof Expr.Identifier && pattern1.isTypePattern()) {
      String name    = ((Expr.Identifier) pattern1).identifier.getStringValue();
      Expr   binding = bindings.get(name);
      if (binding == null) {
        bindings.put(name, pattern2);
        return true;
      }
      if (binding instanceof Expr.VarDecl && pattern2 instanceof Expr.Identifier &&
          ((Expr.VarDecl)binding).name.getStringValue().equals(((Expr.Identifier) pattern2).identifier.getStringValue())) {
        return true;
      }
      if (binding.isLiteral() && binding.isConst && pattern2.isLiteral() && pattern2.isConst) {
        return RuntimeUtils.switchEquals(binding.constValue, pattern2.constValue);
      }
      return false;
    }
    return false;
  }

  public static JactlType visitConstructorPattern(Resolver resolver, Expr.ConstructorPattern expr) {
    resolver.resolve(expr.typeExpr);
    resolver.resolve(expr.args);
    JactlType            parentType = expr.typeExpr.patternType();
    JactlClassDescriptor descriptor = parentType.getJactlClassDescriptor();
    if (descriptor != null) {
      List<Map.Entry<String, JactlType>> constructorArgs = new ArrayList<>(descriptor.getAllMandatoryFields().entrySet());
      // Transform unnamed args into named args
      if (expr.args instanceof Expr.ListLiteral) {
        Expr.MapLiteral mapLiteral = new Expr.MapLiteral(expr.args.location);
        mapLiteral.literalKeyMap = new LinkedHashMap<>();
        List<Expr> exprs = ((Expr.ListLiteral) expr.args).exprs;
        if (exprs.size() != constructorArgs.size()) {
          resolver.error("Argument count for constructor pattern does not match mandatory field count of " + constructorArgs.size(), expr.args.location);
        }
        for (int i = 0; i < Math.min(exprs.size(), constructorArgs.size()); i++) {
          Expr                         arg              = exprs.get(i);
          Map.Entry<String, JactlType> constructorParam = constructorArgs.get(i);
          // Check for compatibility and generate appropriate error
          isCompatible(resolver, parentType, constructorParam.getValue(), arg);
          mapLiteral.literalKeyMap.put(constructorParam.getKey(), arg);
          Expr.Literal fieldName = new Expr.Literal(arg.location.newIdent(constructorParam.getKey()));
          resolver.resolve(fieldName);
          mapLiteral.entries.add(Pair.of(fieldName, arg));
        }
        expr.args = mapLiteral;
      }
      else {
        // Validate that the fields listed actually exist and that types are compatible
        for (Pair<Expr,Expr> pair: ((Expr.MapLiteral)expr.args).entries) {
          String fieldName = (String)pair.first.constValue;
          if (!descriptor.getAllFields().containsKey(fieldName)) {
            resolver.error("Field " + fieldName + " does not exist in class " + parentType, pair.first.location);
            continue;
          }
          JactlType fieldType   = descriptor.getField(fieldName);
          JactlType patternType = pair.second.patternType();
          // Check for compatibility
          isCompatible(resolver, parentType, fieldType, pair.second);
        }
      }
    }
    return expr.type = parentType;
  }

  public static JactlType visitSwitchCase(Resolver resolver, Expr.SwitchCase caseExpr) {
    // Work out type from switch expression type if unknown
    List<Pair<Expr, Expr>> list = new ArrayList<>();
    for (Pair<Expr, Expr> exprExprPair : caseExpr.patterns) {
      Expr pattern = exprExprPair.first;
      if (pattern instanceof Expr.Identifier && ((Expr.Identifier) pattern).identifier.is(UNDERSCORE)) {
        pattern.type = ANY;
      }
      else if (pattern instanceof Expr.VarDecl) {
        // Work out type from switch expression type if unknown
        if (pattern.type.is(UNKNOWN)) {
          pattern.type = caseExpr.switchSubject.type;
        }
        else if (!caseExpr.switchSubject.type.isConvertibleTo(pattern.type)) {
          resolver.error("Type of binding variable (" + pattern.type + ") not compatible with switch expression type (" + caseExpr.switchSubject.type + ")", pattern.location);
        }
        Stmt.VarDecl varDecl = resolver.createVarDecl((Expr.VarDecl) pattern);
        resolver.resolve(varDecl);
        resolver.insertStmt(varDecl);
      }
      else {
        pattern = resolvePattern(resolver, pattern);
        if (pattern instanceof Expr.TypeExpr && ((Expr.TypeExpr) pattern).typeVal.is(CLASS)) {
          ((Expr.TypeExpr) pattern).typeVal = ((Expr.TypeExpr) pattern).typeVal.createInstanceType();
        }
      }
      resolver.resolve(exprExprPair.second);
      Pair<Expr, Expr> apply = Pair.of(pattern, exprExprPair.second);
      list.add(apply);
    }
    caseExpr.patterns = list;
    resolver.resolve(caseExpr.result);
    return caseExpr.type = ANY;
  }

  private static Expr resolvePattern(Resolver resolver, Expr pattern) {
    if (!(pattern instanceof Expr.TypeExpr) || !pattern.patternType().is(INSTANCE,CLASS)) {
      resolver.resolve(pattern);
      return pattern;
    }
    // If pattern is a TypeExpr and potentially a class name then we need to check to make
    // sure that the last "class name" in the dotted list is actually a class and if it is
    // actually a static field turn the pattern into a literal (based on the field value)
    Expr.TypeExpr typeExpr  = (Expr.TypeExpr)pattern;
    JactlType     typeVal   = typeExpr.typeVal;
    List<Expr> className = typeVal.getClassNameExprs();
    if (!typeVal.isHostClass()) {
      if (className.size() == 1 && className.get(0) instanceof Expr.Identifier) {
        // Check for a constant
        Expr.Identifier identifier = (Expr.Identifier) className.get(0);
        Expr.VarDecl    constant   = resolver.getStaticImports().get(identifier.identifier.getStringValue());
        if (constant != null) {
          Expr.Literal literal = (Expr.Literal) resolver.literalDefaultValue(pattern.location, constant.type);
          literal.value.setValue(constant.constValue);
          resolver.resolve(literal);
          return literal;
        }
      }
    }
    if (typeVal.isHostClass() || className.size() == 1 || resolver.lookupClass(className, true) != null) {
      resolver.resolve(typeExpr);
      return typeExpr;
    }
    Expr.Identifier identifier = (Expr.Identifier) className.get(className.size() - 1);
    String          fieldName  = identifier.identifier.getStringValue();
    className = className.subList(0,className.size() - 1);
    // We must have a proper class name or we will throw a resolver.error now
    JactlClassDescriptor descriptor = (JactlClassDescriptor)resolver.lookupClass(className, false);
    JactlType            fieldType  = null;
    if (descriptor == null) {
      resolver.error("No such class static field '" + fieldName, identifier.location);
    }
    else {
      fieldType = descriptor.getStaticField(fieldName);
      if (fieldType == null) {
        resolver.error("No class static field '" + fieldName + "' for class " + descriptor.getSimpleName(), identifier.location);
      }
      else {
        Expr.Literal literal = (Expr.Literal)resolver.literalDefaultValue(pattern.location, fieldType);
        literal.value.setValue(descriptor.getStaticFieldValue(fieldName));
        resolver.resolve(literal);
        return literal;
      }
    }
    return pattern;
  }

  private static List<Pair<Expr,Expr>> validateSwitchPatterns(Resolver resolver, List<Pair<Expr,Expr>> exprs) {
    return _validateSwitchPattern(resolver, exprs, new HashSet<>());
  }

  private static List<Pair<Expr,Expr>> _validateSwitchPattern(Resolver resolver, List<Pair<Expr,Expr>> exprs, Set<String> bindingVars) {
    return exprs.stream()
                .map(p -> Pair.of(_validatePatternAndVarDecl(resolver, p.first, bindingVars), p.second))
                .collect(Collectors.toList());
  }

  // For top level VarDecl we don't set their type (if they are 'var') as we will do that during
  // resolve and try to match type with subject type. For all nested VarDecl we will set any unknown
  // types to ANY.
  private static Expr _validatePatternAndVarDecl(Resolver resolver, Expr expr, Set<String> bindingVars) {
    if (expr instanceof Expr.VarDecl) {
      String name = ((Expr.VarDecl) expr).name.getStringValue();
      if (bindingVars.contains(name)) {
        resolver.error("Binding variable '" + name + "' already declared in switch pattern", expr.location);
      }
      bindingVars.add(name);
      return expr;
    }
    else {
      return _validateSwitchPattern(resolver, expr, bindingVars, new HashSet<>());
    }
  }
  
  /**
   * Validate variables in pattern of a switch case and replace Identifier with VarDecl where appropriate.
   *
   * @param resolver
   * @param expr        the pattern
   * @param bindingVars the binding variables for the entire case
   * @param varsSeen    binding variables seen in this pattern
   * @return transformed expression
   */
  private static Expr _validateSwitchPattern(Resolver resolver, Expr expr, Set<String> bindingVars, Set<String> varsSeen) {
    if (expr instanceof Expr.ListLiteral) {
      Expr.ListLiteral listExpr = (Expr.ListLiteral) expr;
      List<Expr>       list     = new ArrayList<>();
      for (Expr e1 : listExpr.exprs) {
        Expr validateSwitchPattern = _validateSwitchPattern(resolver, e1, bindingVars, varsSeen);
        list.add(validateSwitchPattern);
      }
      listExpr.exprs = list;
      listExpr.exprs.stream()
                    .filter(e -> e instanceof Expr.Identifier && ((Expr.Identifier) e).identifier.is(STAR))
                    .skip(1)
                    .findFirst()
                    .ifPresent(value -> resolver.error("'" + STAR.asString + "' can only appear once in a list/map pattern", value.location));
      return listExpr;
    }
    if (expr instanceof Expr.MapLiteral) {
      Expr.MapLiteral mapLiteral = (Expr.MapLiteral)expr;
      if (mapLiteral.literalKeyMap == null) {
        resolver.error("Field names must be constant strings",
              mapLiteral.entries.stream().filter(pair -> !(pair.first instanceof Expr.Literal)).map(p -> p.first).findFirst().orElse(expr).location);
      }
      List<Pair<Expr, Expr>> list = new ArrayList<>();
      for (Pair<Expr, Expr> entry : mapLiteral.entries) {
        if (!(entry.first instanceof Expr.Literal)) {
          resolver.error("Expected string constant for map key", entry.first.location);
        }
        Pair<Expr, Expr> apply = Pair.of(entry.first, _validateSwitchPattern(resolver, entry.second, bindingVars, varsSeen));
        list.add(apply);
      }
      mapLiteral.entries = list;
      return mapLiteral;
    }
    if (expr instanceof Expr.ConstructorPattern) {
      Expr.ConstructorPattern constructorPattern = (Expr.ConstructorPattern) expr;
      if (constructorPattern.args instanceof Expr.MapLiteral) {
        Expr.MapLiteral args = (Expr.MapLiteral) constructorPattern.args;
        List<Pair<Expr, Expr>> list = new ArrayList<>();
        for (Pair<Expr, Expr> a : args.entries) {
          Pair<Expr, Expr> exprExprPair = Pair.of(a.first, _validateSwitchPattern(resolver, a.second, bindingVars, varsSeen));
          list.add(exprExprPair);
        }
        args.entries = list;
        Map<String, Expr> map = new LinkedHashMap<>();
        for (Pair<Expr, Expr> p : args.entries) {
          if (map.put(((Expr.Literal) p.first).value.toString(), p.second) != null) {
            throw new IllegalStateException("Duplicate key");
          }
        }
        args.literalKeyMap = map;
      }
      else {
        Expr.ListLiteral args = (Expr.ListLiteral) constructorPattern.args;
        List<Expr>       list = new ArrayList<>();
        for (Expr a : args.exprs) {
          Expr validateSwitchPattern = _validateSwitchPattern(resolver, a, bindingVars, varsSeen);
          list.add(validateSwitchPattern);
        }
        args.exprs = list;
      }
      return constructorPattern;
    }
    if (expr instanceof Expr.VarDecl) {
      String name = ((Expr.VarDecl) expr).name.getStringValue();
      if (bindingVars.contains(name)) {
        resolver.error("Binding variable '" + name + "' already declared in switch pattern", expr.location);
      }
      bindingVars.add(name);
      varsSeen.add(name);
      if (expr.type.is(UNKNOWN)) {
        expr.type = ANY;
      }
      return expr;
    }
    if (expr instanceof Expr.Identifier && !((Expr.Identifier) expr).identifier.is(DOLLAR_IDENTIFIER)) {
      Token name = ((Expr.Identifier) expr).identifier;
      String varName = name.getStringValue();

      // Turn into a Literal value if we have a constant
      Expr.VarDecl varDecl = resolver.lookup(varName, name, false, true);
      if (varDecl != null && varDecl.isConstVar) {
        Expr.Literal literal = (Expr.Literal)Resolver.literalDefaultValue(name, varDecl.type);
        literal.value.setValue(varDecl.constValue);
        return literal;
      }

      // Otherwise, if first occurrence then create a VarDecl for the binding var.
      // We will check for clash with other variables later.
      if (!name.is(UNDERSCORE,STAR)) {
        if (!bindingVars.contains(varName)) {
          bindingVars.add(varName);
          varsSeen.add(varName);
          expr = Utils.createVarDeclExpr(name, ANY, new Token(EQUAL, name), null, false, false, true, false);
        }
        else {
          // Check if we are first use in this pattern. Previous patterns for the case (separate by commas)
          // might have the VarDecl in which case we need to know to reinitialise value first time bound in
          // this pattern.
          if (!varsSeen.contains(varName)) {
            ((Expr.Identifier)expr).firstTimeInPattern = true;
            varsSeen.add(varName);
          }
        }
      }
      return expr;
    }
    if (expr instanceof Expr.TypeExpr && ((Expr.TypeExpr) expr).typeVal.is(CLASS,INSTANCE)) {
      JactlType       typeVal         = ((Expr.TypeExpr) expr).typeVal;
      List<Expr>      classNameExprs  = typeVal.getClassNameExprs();
      if (classNameExprs != null) {
        // Check for class so we know whether type is a host class or not below
        // NOTE: this is for when class has been imported and we don't know at parse time whether
        //       we have a host class or not
        ClassDescriptor classDescriptor = resolver.lookupClass(classNameExprs, true);
        if (classDescriptor != null) {
          typeVal.setClassDescriptor(classDescriptor);
        }
      }
      
      if (!typeVal.isHostClass()) {
        // Check that we don't have a constant that matches the class name of the TypeExpr
        List<Expr> className = classNameExprs;
        if (className.size() == 1 && className.get(0) instanceof Expr.Identifier) {
          Expr.Identifier ident   = (Expr.Identifier) className.get(0);
          Expr.VarDecl    varDecl = resolver.lookup(ident.identifier.getStringValue(), ident.identifier, false, true);
          if (varDecl != null && varDecl.isConstVar) {
            Expr.Literal literal = (Expr.Literal) Resolver.literalDefaultValue(ident.identifier, varDecl.type);
            literal.value.setValue(varDecl.constValue);
            return literal;
          }
        }
      }
      return expr;
    }
    return expr;
  }

}
