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

package io.jactl.runtime;

import io.jactl.JactlType;
import io.jactl.Properties;
import io.jactl.Utils;
import io.jactl.compiler.MethodRef;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Container to hold the Matcher and the source string so that we can tell
 * when doing "global" matching whether we continue matching from where we left
 * off or not.
 * <p>
 * We use this object for capture variables. Every reference to $1, $2, etc. is
 * turned into a reference that points to the pseudo $@ variable in the local scope
 * which is an instance of this class.
 * This means that the same RegexMatcher can be used by multiple regex patterns if
 * the current code block has multiple regexes.
 * </p>
 * In particular, we can support code like this:
 * <pre>
 *   while (x =~ /a/ &amp;&amp; y =~ /([a-z])/g) { x += $1 }
 * </pre>
 * <p>
 * The looping of the while block and use of the 'g' modifier requires us to remember
 * where we were when matching against y but since we reuse the same RegexMatcher (and
 * same Matcher) for the two regex matches we can't use the Matcher object to remember
 * where we were up to and have to track this ourselves.
 * </p>
 * <p>
 * Note that we only support one regex with the 'g' modifier in any while/for loop and
 * this is detected at compile time.
 * </p>
 * <p>
 * We therefore keep two Matcher objects, one for 'g' patterns and one for other patterns.
 * Since we support checkpointing and restoration of state, we need to be able to
 * restore our state and continue from where we were which means we need to track our
 * matching anyway and can't rely on the Matcher internal state.
 * </p>
 */
public class RegexMatcher implements Checkpointable {
  private static final int VERSION = 2;

  private static final ThreadLocal<LinkedHashMap<String, Pattern>> patternCache = ThreadLocal.withInitial(
    () -> new LinkedHashMap(16, 0.75f, true) {
      @Override
      protected boolean removeEldestEntry(Map.Entry eldest) {
        return size() > Properties.PATTERN_CACHE_SIZE;
      }
    });

  private JactlMatcher globalMatcher    = new GlobalMatcher();
  private JactlMatcher nonGlobalMatcher = new NonGlobalMatcher();
  private boolean      lastWasGlobal;         // Whether last match was a global one
  public  boolean      captureAsNums;         // Whether to try to parse strings that look like numbers as numbers

  // Create Method objects to avoid expensive reflection every time
  public static final MethodRef REGEX_FIND_METHOD       = Utils.getMethod(RegexMatcher.class, "regexFind", String.class, String.class, boolean.class, String.class, String.class, int.class);
  public static final MethodRef REGEX_SUBSTITUTE_METHOD = Utils.getMethod(RegexMatcher.class, "regexSubstitute", String.class, String.class, String.class, boolean.class, String.class, String.class, int.class);
  public static final MethodRef REGEX_FIND_NEXT_METHOD    = Utils.getMethod(RegexMatcher.class, "regexFindNext");
  public static final MethodRef REGEX_GROUP_METHOD        = Utils.getMethod(RegexMatcher.class, "regexGroup", int.class);
  public static final MethodRef APPEND_REPLACEMENT_METHOD = Utils.getMethod(RegexMatcher.class, "appendReplacement", StringBuffer.class, String.class);
  public static final MethodRef APPEND_TAIL_METHOD        = Utils.getMethod(RegexMatcher.class, "appendTail", StringBuffer.class);
  
  @Override public void _$j$checkpoint(Checkpointer checkpointer) {
    checkpointer.writeType(JactlType.MATCHER);
    checkpointer.writeCInt(VERSION);
    globalMatcher.checkpoint(checkpointer);
    nonGlobalMatcher.checkpoint(checkpointer);
    checkpointer.writeBoolean(lastWasGlobal);
    checkpointer.writeBoolean(captureAsNums);
  }

  @Override public void _$j$restore(Restorer restorer) {
    restorer.expectTypeEnum(JactlType.TypeEnum.MATCHER);
    restorer.expectCInt(VERSION, "Bad version");
    globalMatcher.restore(restorer);
    nonGlobalMatcher.restore(restorer);
    lastWasGlobal = restorer.readBoolean();
    captureAsNums = restorer.readBoolean();
  }

  /**
   * Get Matcher for given string, regex, and modifiers. Uses a cache of Pattern objects to avoid continual
   * recompilation of the same patterns.
   *
   * @param str       the string
   * @param regex     the regex pattern
   * @param modifiers the modifiers
   * @param source    source code (for error reporting)
   * @param offset    offset into source code (for error reporting)
   * @return a Matcher
   */
  public static Matcher getMatcher(String str, String regex, String modifiers, String source, int offset) {
    if (str == null) {
      throw new NullError("Null string in regex match", source, offset);
    }
    if (regex == null) {
      throw new NullError("Null regex in regex match", source, offset);
    }
    LinkedHashMap<String, Pattern> cache = patternCache.get();
    String                         key   = regex + "/" + modifiers;
    Pattern pattern = cache.get(key);
    if (pattern == null) {
      try {
        int flags = 0;
        for (int i = 0; i < modifiers.length(); i++) {
          switch (modifiers.charAt(i)) {
            case Utils.REGEX_CASE_INSENSITIVE:
              flags += Pattern.CASE_INSENSITIVE;
              break;
            case Utils.REGEX_MULTI_LINE_MODE:
              flags += Pattern.MULTILINE;
              break;
            case Utils.REGEX_DOTALL_MODE:
              flags += Pattern.DOTALL;
              break;
            default:
              throw new RuntimeError("Unexpected regex modifier '" + modifiers.charAt(i) + "'", source, offset);
          }
        }
        pattern = Pattern.compile(regex, flags);
      }
      catch (PatternSyntaxException e) {
        throw new RuntimeError("Pattern error: " + e.getMessage(), source, offset);
      }
      cache.put(key, pattern);
      if (cache.size() > Properties.PATTERN_CACHE_SIZE) {
        cache.remove(cache.keySet().iterator().next());
      }
    }
    // If we have a maxExecution time or maxLoopIterations then wrap the string in a TimeoutCharSequence
    // that checks for timeout/loop count limit every 100 calls to charAt()
    if (RuntimeState.hasLimits()) {
      return pattern.matcher(new TimeoutCharSequence(str, source, offset));
    }
    return pattern.matcher(str);
  }

  /**
   * We are doing a "find" rather than a "match" if the global modifier is set and the source string is unchanged. In
   * this case we continue the searching from the last unmatched char in the source string. If the source string has
   * changed then we revert to a "match". We update the Matcher in the RegexMatcher object if the Matcher changes.
   *
   * @param str            the string being matched
   * @param regex          the regex pattern
   * @param globalModifier true if find is a global find ('g' modifier used)
   * @param modifiers      other modifiers for the search (doesn't include 'g' or 'r' or 'n')
   * @param source         the source code
   * @param offset         the offset into the source
   * @return true if regex find/match succeeds
   */
  public boolean regexFind(String str, String regex, boolean globalModifier, String modifiers, String source, int offset) {
    if (globalModifier) {
      lastWasGlobal = true;
      return globalMatcher.regexFind(str, regex, modifiers, source, offset);
    }

    // No global modifier so start from scratch and leave lastPos untouched
    lastWasGlobal = false;
    return nonGlobalMatcher.regexFind(str, regex, modifiers, source, offset);
  }

  public boolean regexFindNext() {
    // Only ever called on global modifier for global search/replace
    return globalMatcher.regexFindNext();
  }

  public String regexSubstitute(String str, String regex, String replace, boolean globalModifier, String modifiers, String source, int offset) {
    if (globalModifier) {
      lastWasGlobal = true;
      return globalMatcher.regexSubstitute(str, regex, replace, modifiers, source, offset);
    }

    lastWasGlobal = false;
    return nonGlobalMatcher.regexSubstitute(str, regex, replace, modifiers, source, offset);
  }

  public Object regexGroup(int group) {
    return (lastWasGlobal ? globalMatcher : nonGlobalMatcher).regexGroup(group, captureAsNums);
  }

  public void appendReplacement(StringBuffer sb, String replacement) {
    (lastWasGlobal ? globalMatcher : nonGlobalMatcher).appendReplacement(sb, replacement);
  }

  public void appendTail(StringBuffer sb) {
    (lastWasGlobal ? globalMatcher : nonGlobalMatcher).appendTail(sb);
  }

  //////////////////////////////////////////////////////////////////

  private abstract static class JactlMatcher {
    public Matcher matcher;
    public String  str;              // String to match against
    public boolean matched;          // Result of last match
    public int     matchStart = -1;  // start of the current match or -1 if none
    public int     appendPos = 0;    // next position to copy from during a substitution
    public int     lastPos;          // For global matches remembers where last match finished
    public String  regex;
    public String  modifiers;
    public String  source;
    public int     sourceOffset;

    abstract boolean regexFind(String str, String regex, String modifiers, String source, int offset);
    abstract boolean regexFindNext();
    abstract String  regexSubstitute(String str, String regex, String replace, String modifiers, String source, int offset);
    abstract void _restore(boolean haveMatcher);

    public void checkpoint(Checkpointer checkpointer) {
      checkpointer.writeObject(source);
      checkpointer.writeCInt(sourceOffset);
      checkpointer.writeObject(str);
      checkpointer.writeBoolean(matched);
      checkpointer.writeCInt(matchStart);
      checkpointer.writeCInt(lastPos);
      checkpointer.writeCInt(appendPos);
      checkpointer.writeObject(regex);
      checkpointer.writeObject(modifiers);
      checkpointer.writeBoolean(matcher != null);
    }

    public void restore(Restorer restorer) {
      source       = (String) restorer.readObject();
      sourceOffset = restorer.readCInt();
      str          = (String) restorer.readObject();
      matched      = restorer.readBoolean();
      matchStart   = restorer.readCInt();
      lastPos      = restorer.readCInt();
      appendPos    = restorer.readCInt();
      regex        = (String) restorer.readObject();
      modifiers    = (String) restorer.readObject();
      boolean haveMatcher = restorer.readBoolean();
      _restore(haveMatcher);
    }

    protected void initMatcher(String str, String regex, String modifiers, String source, int offset) {
      this.matcher      = getMatcher(str, regex, modifiers, source, offset);
      this.str          = str;
      this.regex        = regex;
      this.modifiers    = modifiers;
      this.matched      = false;
      this.source       = source;
      this.sourceOffset = offset;
    }

    public Object regexGroup(int group, boolean captureAsNums) {
      if (!matched) {
        return null;
      }
      if (group > matcher.groupCount()) {
        return null;
      }
      String value = matcher.group(group);
      if (!captureAsNums) {
        return value;
      }

      // See if we have a number we can parse
      if (value == null) {
        return null;
      }
      if (value.indexOf('.') == -1) {
        try {
          return Long.parseLong(value);
        }
        catch (NumberFormatException e) {
          // Fall through to BigDecimal instead
        }
      }
      try {
        BigDecimal d = new BigDecimal(value);
        if (RuntimeUtils.digitCount(d) > RuntimeState.getState().getContext().maxDecimalDigits) {
          return value;
        }
        return d;
      }
      catch (NumberFormatException e) {
        return value;
      }
    }

    public void appendReplacement(StringBuffer sb, String replacement) {
      sb.append(str, appendPos, matcher.start())
        .append(replacement);
      appendPos = matcher.end();
    }

    public void appendTail(StringBuffer sb) {
      sb.append(str, appendPos, str.length());
      appendPos = 0;      // reset since we have reached end of substitution
    }
  }

  private static class GlobalMatcher extends JactlMatcher {
    @Override public boolean regexFind(String newStr, String regex, String modifiers, String source, int offset) {
      if (newStr == null) {
        return false;      // null never matches anything
      }

      // Check to see if the Matcher has the same source string
      if (!newStr.equals(str) || !regex.equals(matcher.pattern().pattern()) || lastPos == -1) {
        lastPos = -1;
        initMatcher(newStr, regex, modifiers, source, offset);
      }
      return regexFindNext();
    }

    @Override public boolean regexFindNext() {
      matched = matcher.find();
      if (!matched) {
        matchStart = -1;
        lastPos    = -1;
      }
      else {
        matchStart = matcher.start();
        lastPos    = matcher.end();
      }
      return matched;
    }

    @Override public String regexSubstitute(String str, String regex, String replace, String modifiers, String source, int offset) {
      initMatcher(str, regex, modifiers, source, offset);
      try {
        String result = matcher.replaceAll(replace);
        lastPos = -1;
        return result;
      }
      catch (RuntimeError e) {
        throw e;
      }
      catch (Exception e) {
        throw new RuntimeError("Error during regex substitution", source, offset, e);
      }
    }

    @Override void _restore(boolean haveMatcher) {
      if (haveMatcher) {
        try {
          matcher = getMatcher(str, regex, modifiers, source, sourceOffset);
          if (matched) {
            matched = matcher.find(matchStart);
          }
        }
        catch (RuntimeError e) {
          throw new IllegalStateException(e.getMessage(), e);
        }
      }
    }
  }

  private static class NonGlobalMatcher extends JactlMatcher {
    @Override public boolean regexFind(String str, String regex, String modifiers, String source, int offset) {
      if (str == null) {
        return matched = false;       // null never matches
      }
      initMatcher(str, regex, modifiers, source, offset);
      matched = matcher.find();
      matchStart = matched ? matcher.start() : -1;
      return matched;
    }

    @Override public boolean regexFindNext() {
      throw new IllegalStateException("Internal error: regexFindNext() invoked on non-global matcher");
    }

    @Override public String regexSubstitute(String str, String regex, String replace, String modifiers, String source, int offset) {
      initMatcher(str, regex, modifiers, source, offset);
      try {
        return matcher.replaceFirst(replace);
      }
      catch (RuntimeError e) {
        throw e;
      }
      catch (Exception e) {
        throw new RuntimeError("Error during regex substitution", source, offset, e);
      }
    }

    @Override void _restore(boolean haveMatcher) {
      if (haveMatcher) {
        try {
          matcher = getMatcher(str, regex, modifiers, source, sourceOffset);
          // Repopulate match groups for capture vars
          matcher.find();
        }
        catch (RuntimeError e) {
          throw new IllegalStateException(e.getMessage(), e);
        }
      }
    }
  }
  
  private static class TimeoutCharSequence implements CharSequence {
    RuntimeState state = RuntimeState.getState();
    CharSequence str;
    String source;
    int    sourceOffset;
    
    public TimeoutCharSequence(CharSequence str, String source, int sourceOffset) {
      this.str = str;
      this.source = source;
      this.sourceOffset = sourceOffset;
    }
    
    @Override public int length() {
      return str.length();
    }

    @Override public char charAt(int index) {
      state.checkNthTimeout(source, sourceOffset);
      return str.charAt(index);
    }

    @Override public CharSequence subSequence(int start, int end) {
      return new TimeoutCharSequence(str.subSequence(start, end), source, sourceOffset);
    }

    @Override public String toString() {
      return str.toString();
    }
  }
}
