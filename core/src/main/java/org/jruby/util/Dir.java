/***** BEGIN LICENSE BLOCK *****
 * Version: EPL 2.0/GPL 2.0/LGPL 2.1
 *
 * The contents of this file are subject to the Eclipse Public
 * License Version 2.0 (the "License"); you may not use this file
 * except in compliance with the License. You may obtain a copy of
 * the License at http://www.eclipse.org/legal/epl-v20.html
 *
 * Software distributed under the License is distributed on an "AS
 * IS" basis, WITHOUT WARRANTY OF ANY KIND, either express or
 * implied. See the License for the specific language governing
 * rights and limitations under the License.
 *
 * Copyright (C) 2007, 2008 Ola Bini <ola@ologix.com>
 *
 * Alternatively, the contents of this file may be used under the terms of
 * either of the GNU General Public License Version 2 or later (the "GPL"),
 * or the GNU Lesser General Public License Version 2.1 or later (the "LGPL"),
 * in which case the provisions of the GPL or the LGPL are applicable instead
 * of those above. If you wish to allow use of your version of this file only
 * under the terms of either the GPL or the LGPL, and not to allow others to
 * use your version of this file under the terms of the EPL, indicate your
 * decision by deleting the provisions above and replace them with the notice
 * and other provisions required by the GPL or the LGPL. If you do not delete
 * the provisions above, a recipient may use your version of this file under
 * the terms of any one of the EPL, the GPL or the LGPL.
 ***** END LICENSE BLOCK *****/

package org.jruby.util;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import jnr.posix.FileStat;
import org.jcodings.Encoding;
import org.jcodings.specific.ASCIIEncoding;
import org.jruby.Ruby;
import org.jruby.RubyEncoding;
import org.jruby.RubyFile;
import org.jruby.anno.CRuby;
import org.jruby.platform.Platform;

import static org.jruby.api.Convert.asJavaString;
import static org.jruby.runtime.Helpers.memchr;
import static org.jruby.util.ByteList.NULL_ARRAY;
import static org.jruby.util.ByteList.memcmp;
import static org.jruby.util.StringSupport.EMPTY_STRING_ARRAY;
import static org.jruby.util.StringSupport.codePoint;

/**
 * This class exists as a counterpart to the dir.c file in
 * MRI source. It contains many methods useful for
 * File matching and Globbing.
 *
 * @author <a href="mailto:ola.bini@ki.se">Ola Bini</a>
 */
public class Dir {
    public final static boolean DOSISH = Platform.IS_WINDOWS;
    public final static boolean CASEFOLD_FILESYSTEM = DOSISH || Platform.IS_MAC;

    public final static int FNM_NOESCAPE = 0x01;
    public final static int FNM_PATHNAME = 0x02;
    public final static int FNM_DOTMATCH = 0x04;
    public final static int FNM_CASEFOLD = 0x08;

    public final static int FNM_GLOB_SKIPDOT = 0x80;

    public final static int FNM_SYSCASE = CASEFOLD_FILESYSTEM ? FNM_CASEFOLD : 0;

    public final static int FNM_NOMATCH = 1;
    public final static int FNM_ERROR   = 2;

    public final static byte[] EMPTY = NULL_ARRAY; // new byte[0];
    public final static byte[] SLASH = new byte[]{'/'};
    public final static byte[] STAR = new byte[]{'*'};
    public final static byte[] DOUBLE_STAR = new byte[]{'*','*'};
    private final static byte[] TRIPLE_STAR = new byte[]{'*','*','*'};

    private static boolean isdirsep(int c) {
        return c == '/' || DOSISH && c == '\\';
    }

    private static boolean isdirsep(byte c) {
        return isdirsep((int)(c & 0xFF));
    }

    static class FilenameMatch {
        int pcur;
        int scur;
        final int flags;
        final boolean escape;
        final boolean pathname;
        final boolean period;
        final boolean nocase;

        FilenameMatch(int pcur, int scur, int flags) {
            this.pcur = pcur;
            this.scur = scur;
            this.flags = flags;
            this.escape = (flags & FNM_NOESCAPE) == 0;
            this.pathname = (flags & FNM_PATHNAME) != 0;
            this.period = (flags & FNM_DOTMATCH) == 0;
            this.nocase = (flags & FNM_CASEFOLD) != 0;
        }

        @CRuby(value = "fnmatch_helper", file = "dir.c")
        int helper(byte[] pbytes, int pend, byte[] sbytes, int send, Encoding enc) {
            int s = scur;
            int p = pcur;

            int ptmp = -1;
            int stmp = -1;

            if (s < send && p < pend) {
                if (period && sbytes[s] == '.' && pbytes[unescape(pbytes, p)] != '.') { /* leading period */
                    return FNM_NOMATCH;
                }
            }

            try { // RETURN macro in MRI
                while (true) {
                    // in place of expected C null char check that falls into default in switch below
                    if (p >= pend) {
                        if (isEnd(sbytes, s, send)) {
                          return 0;
                        }

                        // failed: duplicated below due to inability to goto
                        if (ptmp != -1 && stmp != -1) {
                          p = ptmp;
                          stmp++; /* !ISEND(*stmp) */
                          s = stmp;
                          continue;
                        }
                        return FNM_NOMATCH;
                    }

                    switch (pbytes[p]) {
                        case '*':
                            do p++; while (p < pend && pbytes[p] == '*');
                            if (isEnd(pbytes, unescape(pbytes, p), pend)) {
                                return 0;
                            }
                            if (isEnd(sbytes, s, send)) {
                                return FNM_NOMATCH;
                            }
                            ptmp = p;
                            stmp = s;
                            continue;

                        case '?':
                            if (isEnd(sbytes, s, send)) {
                                return FNM_NOMATCH;
                            }
                            p++;
                            s += StringSupport.length(enc, sbytes, s, send);
                            continue;

                        case '[':
                            if (isEnd(sbytes, s, send)) {
                                return FNM_NOMATCH;
                            }
                            int t = bracket(pbytes, p + 1, pend, sbytes, s, send, enc);
                            if (t != -1) {
                                p = t;
                                s += StringSupport.length(enc, sbytes, s, send);
                                continue;
                            }
                            break; // branch to failed

                        default:
                            p = unescape(pbytes, p);
                            if (isEnd(sbytes, s, send)) {
                                return isEnd(pbytes, p, pend) ? 0 : FNM_NOMATCH;
                            }
                            if (isEnd(pbytes, p, pend)) {
                                break; // branch to failed
                            }

                            // TODO: MBC
                            int r = StringSupport.preciseLength(enc, pbytes, p, pend);
                            if (!StringSupport.MBCLEN_CHARFOUND_P(r)) {
                                break; // branch to failed
                            }
                            if (r <= send - s && memcmp(pbytes, p, r, sbytes, s, r) == 0) {
                                p += r;
                                s += r;
                                continue;
                            }
                            if (DOSISH && (pathname && isdirsep(pbytes[p]) && isdirsep(sbytes[s]))) {
                            } else {
                                if (!nocase) {
                                    break; // branch to failed
                                }

                                // TODO: Use JOni case folding
                                if (Character.toLowerCase(codePoint(enc, pbytes, p, pend)) !=
                                        Character.toLowerCase(codePoint(enc, sbytes, s, send))) {
                                    break; // branch to failed
                                }

                            }
                            p += r;
                            s += StringSupport.length(enc, sbytes, s, send);
                            continue;
                    }

                    // failed: duplicated above due to inability to goto
                    // reached by breaking from above switch rather than continuing
                    {
                        if (ptmp != -1 && stmp != -1) {
                            p = ptmp;
                            stmp++; /* !ISEND(*stmp) */
                            s = stmp;
                            continue;
                        }
                        return FNM_NOMATCH;
                    }
                }
            } finally {
                // RETURN macro in MRI
                pcur = p;
                scur = s;
            }
        }

        public int bracket(byte[] pbytes, int p, int pend, byte[] sbytes, int s, int send, Encoding enc) {
            boolean not = false;
            boolean ok = false;
            int r;
            int c1, c2;

            if (p >= pend) return -1;

            if (pbytes[p] == '!' || pbytes[p] == '^') {
                not = true;
                p++;
            }

            while (true) {
                // in place of null terminator logic
                {
                    if (p >= pend) return -1;
                    if (pbytes[p] == ']') break;
                }

                int t1 = p;
                if(escape && pbytes[t1] == '\\') {
                    t1++;
                }
                if (t1 >= pend) return -1;
                p = t1 + (r = StringSupport.length(enc, pbytes, t1, pend));
                if (p >= pend) return -1;
                if (pbytes[p] == '-' && pbytes[p+1] != ']') {
                    int t2 = p + 1;
                    int r2;
                    if (escape && pbytes[t2] == '\\') {
                        t2++;
                    }
                    if (t2 >= pend) return -1;
                    p = t2 + (r2 = StringSupport.length(enc, pbytes, t2, pend));
                    if (ok) continue;
                    if ((r <= (send-s) && memcmp(pbytes, t1, r, sbytes, s, r) == 0) ||
                            (r2 <= (send-s) && memcmp(pbytes, t2, r2, sbytes, s, r2) == 0)) {
                        ok = true;
                        continue;
                    }
                    c1 = codePoint(enc, sbytes, s, send);
                    // TODO: Use JOni case folding
                    if (nocase) c1 = Character.toUpperCase(c1);
                    c2 = codePoint(enc, pbytes, t1, pend);
                    if (nocase) c2 = Character.toUpperCase(c2);
                    if (c1 < c2) continue;
                    c2 = codePoint(enc, pbytes, t2, pend);
                    if (nocase) c2 = Character.toUpperCase(c2);
                    if (c1 > c2) continue;
                } else {
                    if (ok) continue;
                    if (r <= (send-s) && memcmp(pbytes, t1, r, sbytes, s, r) == 0) {
                        ok = true;
                        continue;
                    }
                    if (!nocase) continue;
                    c1 = Character.toUpperCase(codePoint(enc, sbytes, s, send));
                    c2 = Character.toUpperCase(codePoint(enc, pbytes, p, pend));
                    if (c1 != c2) continue;
                }
                ok = true;
            }

            return ok == not ? -1 : p + 1;
        }

        private int unescape(byte[] bytes, int i) {
            if (escape && i < bytes.length && bytes[i] == '\\') {
                return i + 1;
            }
            return i;
        }

        private boolean isEnd(byte[] sbytes, int s, int send) {
            return s >= send || (pathname && isdirsep(sbytes[s]));
        }

    }

    public static int fnmatch(
            byte[] bytes, int pstart, int pend,
            byte[] string, int sstart, int send, int flags) {
        return fnmatch(bytes, pstart, pend, string, sstart, send, flags, ASCIIEncoding.INSTANCE);
    }

    public static int fnmatch(
            byte[] bytes, int pstart, int pend,
            byte[] string, int sstart, int send, int flags, Encoding enc) {

        // This method handles '**/' patterns and delegates to
        // fnmatch_helper for the main work.

        boolean period = (flags & FNM_DOTMATCH) == 0;
        boolean pathname = (flags & FNM_PATHNAME) != 0;

        int pat_pos = pstart;
        int str_pos = sstart;
        int ptmp = -1;
        int stmp = -1;

        if (pathname) {
            while (true) {
                if (isDoubleStarAndSlash(bytes, pat_pos)) {
                    do { pat_pos += 3; } while (isDoubleStarAndSlash(bytes, pat_pos));
                    ptmp = pat_pos;
                    stmp = str_pos;
                }

                FilenameMatch fnmatch = new FilenameMatch(pat_pos, str_pos, flags);
                if (fnmatch.helper(bytes, pend,
                        string, send, enc) == 0) {
                    pat_pos = fnmatch.pcur;
                    str_pos = fnmatch.scur;
                    while (str_pos < send && string[str_pos] != '/') {
                        str_pos++;
                    }
                    if (pat_pos < pend && str_pos < send) {
                        pat_pos++;
                        str_pos++;
                        continue;
                    }
                    if (pat_pos == pend && str_pos == send) {
                        return 0;
                    }
                }
                /* failed : try next recursion */
                if (ptmp != -1 && stmp != -1 && !(period && string[stmp] == '.')) {
                    stmp = nextSlashIndex(string, stmp, send);
                    if (stmp < send) {
                        pat_pos = ptmp;
                        stmp++;
                        str_pos = stmp;
                        continue;
                    }
                }
                return FNM_NOMATCH;
            }
        } else {
            FilenameMatch fnmatch = new FilenameMatch(pstart, sstart, flags);
            return fnmatch.helper(bytes, pend, string, send, enc);
        }

    }

    // are we at '**/'
    private static boolean isDoubleStarAndSlash(byte[] bytes, int pos) {
        if ((bytes.length - pos) <= 2) {
            return false; // not enough bytes
        }

        return bytes[pos] == '*'
            && bytes[pos + 1] == '*'
            && bytes[pos + 2] == '/';
    }

    // Length of a recursive glob segment ("**/" or "***/") at pos, or 0 if there is none.
    @CRuby(value = "glob_recursive_length", file = "dir.c")
    private static int recursiveLength(byte[] bytes, int pos, int end) {
        if (end - pos < 3 || bytes[pos] != '*' || bytes[pos + 1] != '*') return 0;
        if (bytes[pos + 2] == '/') return 3;
        if (end - pos >= 4 && bytes[pos + 2] == '*' && bytes[pos + 3] == '/') return 4;
        return 0;
    }

    // "**" recurses into directories; "***" also follows symlinks to directories.
    private static boolean isRecursiveSegment(byte[] segment) {
        return Arrays.equals(segment, DOUBLE_STAR) || Arrays.equals(segment, TRIPLE_STAR);
    }

    // Look for slash, starting from 'start' position, until 'end'.
    private static int nextSlashIndex(byte[] bytes, int start, int end) {
        int idx = start;
        while (idx < end && idx < bytes.length && bytes[idx] != '/') {
            idx++;
        }
        return idx;
    }

    public static List<ByteList> push_glob(Ruby runtime, String cwd, ByteList globByteList, int flags, boolean sort) {
        if (!globByteList.isEmpty()) {
            final ArrayList<ByteList> result = new ArrayList<>();
            push_braces(runtime, cwd, result, globByteList, flags, sort, 0, false);
            return result;
        }

        return Collections.emptyList();
    }

    private interface GlobFunc<T> {
        int call(byte[] ptr, int p, int len, Encoding enc, T ary);
    }

    private static class GlobArgs {
        final GlobFunc<List<ByteList>> func;
        final List<ByteList> arg;
        private int c = -1;

        GlobArgs(GlobFunc<List<ByteList>> func, List<ByteList> arg) {
            this.func = func;
            this.arg = arg;
        }
    }

    private final static GlobFunc<List<ByteList>> push_pattern = (ptr, p, len, enc, ary) -> {
        ary.add(new ByteList(ptr, p, len, enc, true));
        return 0;
    };
    private final static GlobFunc<GlobArgs> glob_caller = (ptr, p, len, enc, args) -> {
        args.c = p;
        return args.func.call(ptr, args.c, len, enc, args.arg);
    };

    /*
     * Process {}'s (example: Dir.glob("{jruby,jython}/README*")
     * Like CRuby, groups after a recursive "**" without '/' are kept and matched per entry by glob_helper.
     */
    private static int push_braces(Ruby runtime, String cwd, List<ByteList> result, ByteList pattern, int flags, boolean sort,
                                   int searchOffset, boolean expandAll) {
        byte[] bytes = pattern.unsafeBytes();
        int begin = pattern.begin();
        int end = begin + pattern.realSize();
        boolean escape = (flags & FNM_NOESCAPE) == 0;
        int[] group = findBraceGroup(bytes, begin + searchOffset, end, escape);

        while (!expandAll && group != null && isMatchedPerEntry(bytes, begin, group[0], group[1])) {
            group = findBraceGroup(bytes, group[1] + 1, end, escape);
        }

        // No braces left to expand. Kept groups and escapes are handled by glob_helper, which may change the bytes.
        if (group == null) {
            return push_globs(runtime, cwd, result, new ByteList(bytes, begin, end - begin, pattern.getEncoding(), true), flags, sort);
        }

        for (ByteList alternative : braceAlternatives(bytes, begin, end, group, escape, pattern.getEncoding())) {
            int status = push_braces(runtime, cwd, result, alternative, flags, sort, group[0] - begin, true);
            if (status != 0) return status;
        }

        return 0; // All braces pushed..
    }

    // {lbrace, rbrace} of the first brace group in bytes[from, end), skipping escaped characters.
    @CRuby(value = "ruby_brace_expand", file = "dir.c")
    private static int[] findBraceGroup(byte[] bytes, int from, int end, boolean escape) {
        int lbrace = -1;
        int nest = 0;

        for (int i = from; i < end; i++) {
            byte c = bytes[i];
            if (c == '{' && nest++ == 0) {
                lbrace = i;
            } else if (c == '}' && lbrace != -1 && --nest == 0) {
                return new int[] { lbrace, i };
            } else if (c == '\\' && escape) {
                i++;
            }
        }

        return null;
    }

    // bytes[begin, end) with the brace group replaced by each of its alternatives.
    @CRuby(value = "ruby_brace_expand", file = "dir.c")
    private static List<ByteList> braceAlternatives(byte[] bytes, int begin, int end, int[] group, boolean escape, Encoding enc) {
        int lbrace = group[0];
        int rbrace = group[1];
        List<ByteList> alternatives = new ArrayList<>();
        int nest = 0;
        int start = lbrace + 1;

        for (int i = start; i <= rbrace; i++) {
            byte c = bytes[i];
            if (i == rbrace || (c == ',' && nest == 0)) {
                ByteList alternative = new ByteList(end - begin);
                alternative.setEncoding(enc);
                alternative.append(bytes, begin, lbrace - begin);
                alternative.append(bytes, start, i - start);
                alternative.append(bytes, rbrace + 1, end - (rbrace + 1));
                alternatives.add(alternative);
                start = i + 1;
            } else if (c == '{') {
                nest++;
            } else if (c == '}') {
                nest--;
            } else if (c == '\\' && escape && i + 1 < rbrace) {
                i++;
            }
        }

        return alternatives;
    }

    // CRuby keeps a group that follows a recursive "**" or "***" segment and has no '/' in it.
    @CRuby(value = "glob_helper", file = "dir.c")
    private static boolean isMatchedPerEntry(byte[] bytes, int begin, int lbrace, int rbrace) {
        for (int i = lbrace + 1; i < rbrace; i++) {
            if (bytes[i] == '/') return false;
        }

        for (int segment = begin; segment + 2 < lbrace; segment++) {
            if ((segment == begin || bytes[segment - 1] == '/') && recursiveLength(bytes, segment, lbrace) != 0) {
                return true;
            }
        }

        return false;
    }

    // Matches if any alternative of the segment's brace groups does.
    @CRuby(value = "dirent_match_brace", file = "dir.c")
    private static boolean fnmatchBraces(byte[] pattern, int pbegin, int pend, byte[] string, int sbegin, int send, int flags) {
        boolean escape = (flags & FNM_NOESCAPE) == 0;
        int[] group = findBraceGroup(pattern, pbegin, pend, escape);
        if (group == null) return fnmatch(pattern, pbegin, pend, string, sbegin, send, flags) == 0;

        for (ByteList alternative : braceAlternatives(pattern, pbegin, pend, group, escape, ASCIIEncoding.INSTANCE)) {
            if (fnmatchBraces(alternative.unsafeBytes(), alternative.begin(), alternative.begin() + alternative.realSize(),
                    string, sbegin, send, flags)) {
                return true;
            }
        }

        return false;
    }

    private static int push_globs(Ruby runtime, String cwd, List<ByteList> ary, ByteList pattern, int flags, boolean sort) {
        flags |= FNM_SYSCASE;
        List<ByteList> tmpAry = new ArrayList<>();
        int globRet = glob_helper(runtime, cwd, pattern, flags, new GlobArgs(push_pattern, tmpAry));
        if (sort) {
            Collections.sort(tmpAry);
        }
        ary.addAll(tmpAry);
        return globRet;
    }

    public static ArrayList<String> braces(String pattern, int flags, ArrayList<String> patterns) {
        boolean escape = (flags & FNM_NOESCAPE) == 0;

        int rbrace = -1;
        int lbrace = -1;

        // Do a quick search for a { to start the search better
        int i = pattern.indexOf('{');

        if(i >= 0) {
            int nest = 0;

            while(i < pattern.length()) {
                char c = pattern.charAt(i);

                if(c == '{') {
                    if(nest == 0) {
                        lbrace = i;
                    }
                    nest += 1;
                }

                if(c == '}') {
                    nest -= 1;
                }

                if(nest == 0) {
                    rbrace = i;
                    break;
                }

                if(c == '\\' && escape) {
                    i += 1;
                }

                i += 1;
            }
        }

        // There was a full {} expression detected, expand each part of it
        // recursively.
        if(lbrace >= 0 && rbrace >= 0) {
            int pos = lbrace;
            String front = pattern.substring(0, lbrace);
            String back = pattern.substring(rbrace + 1);

            while(pos < rbrace) {
                int nest = 0;
                pos += 1;
                int last = pos;

                while(pos < rbrace && !(pattern.charAt(pos) == ',' && nest == 0)) {
                    if(pattern.charAt(pos) == '{') {
                        nest += 1;
                    }
                    if(pattern.charAt(pos) == '}') {
                        nest -= 1;
                    }

                    if(pattern.charAt(pos) == '\\' && escape) {
                        pos += 1;
                        if(pos == rbrace) {
                            break;
                        }
                    }

                    pos += 1;
                }
                String brace_pattern = front + pattern.substring(last, pos) + back;
                patterns.add(brace_pattern);

                braces(brace_pattern, flags, patterns);
            }
        }

        return patterns;
    }

    /* NOTE: Order here is important */
    enum GlobMagic  { PLAIN, ALPHA, MAGICAL }

    private static GlobMagic has_magic(byte[] bytes, int begin, int end, int flags) {
        boolean escape = (flags & FNM_NOESCAPE) == 0;
        int open = 0;
        int braceOpen = 0;
        boolean hasalpha = false;

        for (int i = begin; i < end; i++) {
            switch (bytes[i]) {
            case '?':
            case '*':
                return GlobMagic.MAGICAL;
            case '[':	/* Only accept an open brace if there is a close */
                open++;	/* brace to match it.  Bracket expressions must be */
                continue;	/* complete, according to Posix.2 */
            case ']':
                if (open > 0) return GlobMagic.MAGICAL;

                continue;
            case '{':
                braceOpen++;
                continue;
            case '}':
                if (braceOpen > 0) return GlobMagic.MAGICAL;

                continue;
            case '\\':
                // We treat backslash as a magic character, since otherwise logic in glob_helper does not unescape.
                // See jruby/jruby#5333 for more details.

//                if (escape && i == end) return false;
//                break;

                if (escape) return GlobMagic.MAGICAL; // force magic logic whenever there's escaped chars

                continue;
            default:
                if (Platform.IS_WINDOWS || isAlpha(bytes[i])) {
                    hasalpha = true;
                }
            }
        }

        return hasalpha ? GlobMagic.ALPHA : GlobMagic.PLAIN;
    }

    private static boolean isAlpha(byte b) {
        return Character.isLetter(Byte.toUnsignedInt(b));
    }

    private static int remove_backslashes(byte[] bytes, int index, int end) {
        int i = index;
        for ( ; index < end; index++, i++ ) {
            if (bytes[index] == '\\' && ++index == end) break;

            bytes[i] = bytes[index];
        }
        return i;
    }

    private static int indexOf(byte[] bytes, int begin, int end, final byte ch) {
        for ( int i = begin; i < end; i++ ) {
            if ( bytes[i] == ch ) return i;
        }

        return -1;
    }

    private static byte[] extract_path(byte[] bytes, int begin, int end) {
        int len = end - begin;

        if (len > 1 && bytes[end - 1] == '/' && (!DOSISH || bytes[end - 2] != ':')) len--;

        byte[] alloc = new byte[len];
        System.arraycopy(bytes,begin,alloc,0,len);
        return alloc;
    }

    private static byte[] extractScheme(byte[] path, int begin, int end) {
        int colon = findScheme(path, begin, end);
        if (colon == -1) return null;
        do { colon++; } while (colon < end && path[colon] == '/');
        colon--;
        byte[] scheme = new byte[colon - begin];
        System.arraycopy(path, begin, scheme, 0, colon - begin);
        return scheme;
    }

    private static ByteList prepend(ByteList buf, byte[] prefix) {
        ByteList newbuf = new ByteList(prefix);
        newbuf.setEncoding(buf.getEncoding());
        newbuf.append(buf);
        return newbuf;
    }

    private static byte[] prependScheme(byte[] scheme, byte[] path, int begin, int end) {
        byte [] newpath = new byte[scheme.length + (end - begin)];
        System.arraycopy(scheme, 0, newpath, 0, scheme.length);
        System.arraycopy(path, begin, newpath, scheme.length, end - begin);
        return newpath;
    }

    // Win drive letter X:/
    private static boolean beginsWithDriveLetter(byte[] path, int begin, int end) {
        return DOSISH && begin + 2 < end && path[begin + 1] == ':' && isdirsep(path[begin + 2]);
    }

    private static int findScheme(byte[] path, int begin, int end) {
        String schemeStr = new String(path, begin, Math.min(16, end - begin));
        if (schemeStr.startsWith("uri:classloader:")) return 16;
        if (schemeStr.startsWith("uri:")) return 4;
        if (schemeStr.startsWith("file:")) return 5;
        if (schemeStr.startsWith("classpath:")) return 10;
        if (schemeStr.startsWith("jar:file:")) {
            return memchr(path, begin, '!', end - begin) + 1;
        }
        return -1;
    }

    // Is this nothing or literally root directory for the OS.
    private static boolean isRoot(byte[] base) {
        int length = base.length;

        return length == 0 ||  // empty
               length == 1 && isdirsep(base[0]) || // Just '/'
               length == 3 && beginsWithDriveLetter(base, 0, length); // Just X:/
    }

    private static boolean isAbsolutePath(byte[] path, int begin, int length) {
        return isdirsep(path[begin]) || beginsWithDriveLetter(path, begin, length);
    }

    private static String[] files(final FileResource directory) {
        final String[] files = directory.list();
        return files == null ? EMPTY_STRING_ARRAY : files;
    }

    private static int addToResultIfExists(Ruby runtime, String cwd, byte[] bytes, int begin, int end, Encoding enc,
                                           GlobFunc<GlobArgs> func, GlobArgs arg) {
        final String fileName = decodePath(bytes, begin, end - begin, enc);

        // FIXME: Ultimately JRubyFile.createResource should do this but all 1.7.x is only selectively honoring raw
        // paths and using system drive make it absolute.  MRI does this on many methods we don't.
        if (Platform.IS_WINDOWS && cwd == null && !fileName.isEmpty() && fileName.charAt(0) == '/') {
            cwd = System.getenv("SYSTEMDRIVE");
            if (cwd == null) cwd = "C:";
            cwd = cwd + "/";
        }

        return JRubyFile.createResource(runtime, cwd, fileName).exists() ?
                func.call(bytes, begin, end - begin, enc, arg) :
                0;
    }

    private static int glob_helper(Ruby runtime, String cwd, ByteList path, int flags, GlobArgs arg) {
        int begin = path.getBegin();
        int end = begin + path.length();
        byte[] bytes = path.getUnsafeBytes();
        final byte[] scheme = extractScheme(bytes, begin, end);
        if (scheme != null) path.delete(begin, scheme.length);
        return glob_helper(runtime, cwd, scheme, path, -1, flags, Dir.glob_caller, arg, null);
    }

    private static int glob_helper(Ruby runtime, String cwd, byte[] scheme, ByteList b, int sub, int flags,
                                   GlobFunc<GlobArgs> func, GlobArgs arg, GlobDirectory ancestors) {
        byte[] path = b.getUnsafeBytes();
        int begin = b.getBegin();
        int end = begin + b.length();
        Encoding enc = b.getEncoding();
        int ptr = sub != -1 ? sub : begin;
        GlobMagic nonMagic = CASEFOLD_FILESYSTEM ? GlobMagic.PLAIN : GlobMagic.ALPHA;

        // No magical characters, so we just process it as if it was a single file.
        if (has_magic(path, ptr, end, flags).compareTo(nonMagic) <= 0) {
            if (DOSISH || (flags & FNM_NOESCAPE) == 0) end = remove_backslashes(path, ptr, end);
            if (end <= begin) return 0;

            if (scheme != null) {
                path = prependScheme(scheme, path, begin, end);
                begin = 0;
                end = path.length;
            }

            String pwd = isAbsolutePath(path, begin, end) ? null : cwd;
            return addToResultIfExists(runtime, pwd, path, begin, end, enc, func, arg);
        }

        final ArrayList<ByteList> links = new ArrayList<>();
        int status = 0;
        mainLoop: while(ptr != -1 && status == 0) {
            if (path[ptr] == '/') ptr++;

            int slashIndex = indexOf(path, ptr, end, (byte) '/');
            int segmentEnd = slashIndex == -1 ? end : slashIndex;
            final GlobMagic magical = has_magic(path, ptr, segmentEnd, flags);
            if (magical.compareTo(nonMagic) > 0) {
                do {
                    byte[] base = extract_path(path, begin, ptr);
                    byte[] magic = extract_path(path, ptr, segmentEnd);
                    boolean recursive = false;
                    boolean followSymlinks = false;
                    boolean matchDirOnly = false;

                    FileResource resource = segmentDirectory(runtime, cwd, scheme, path, begin, ptr, enc);
                    if (!resource.isDirectory()) break mainLoop;

                    if (slashIndex != -1 && isRecursiveSegment(magic)) {
                        recursive = true;
                        followSymlinks = Arrays.equals(magic, TRIPLE_STAR);
                        ByteList buf = createPath(base, null, enc);
                        int nextStartIndex;
                        int indexOfSlash = slashIndex;
                        do {
                            nextStartIndex = indexOfSlash + 1;
                            while (nextStartIndex < end && path[nextStartIndex] == '/') nextStartIndex++;
                            indexOfSlash = indexOf(path, nextStartIndex, end, (byte) '/');
                            int nextEndIndex = indexOfSlash == -1 ? end : indexOfSlash;
                            magic = extract_path(path, nextStartIndex, nextEndIndex);
                            if (indexOfSlash != -1) followSymlinks |= Arrays.equals(magic, TRIPLE_STAR);
                        } while (isRecursiveSegment(magic) && indexOfSlash != -1);
                        matchDirOnly = indexOfSlash == -1 && magic.length == 0;

                        // A directory can only be an ancestor once symlinks are followed.
                        if (followSymlinks || ancestors != null) {
                            ancestors = GlobDirectory.push(runtime, resource, ancestors);
                        }

                        int remainingPathStartIndex = Arrays.equals(magic, DOUBLE_STAR) ? nextStartIndex : nextStartIndex - 1;
                        remainingPathStartIndex = base.length > 0 ? remainingPathStartIndex : remainingPathStartIndex + 1;
                        buf.append(path, remainingPathStartIndex, end - remainingPathStartIndex);
                        // Not in MRI but nested ** should not include '.' unless it explicitly asks for them.
                        if ((flags & FNM_DOTMATCH) == 0) flags |= FNM_GLOB_SKIPDOT;
                        status = glob_helper(runtime, cwd, scheme, buf, base.length, flags, func, arg, ancestors);
                        if (status != 0) break;
                    } else if (ancestors != null) {
                        ancestors = GlobDirectory.push(runtime, resource, ancestors);
                    }

                    boolean skipdot = (flags & FNM_GLOB_SKIPDOT) != 0;
                    if (recursive || magical.compareTo(GlobMagic.MAGICAL) >= 0) flags |= FNM_GLOB_SKIPDOT;

                    for (String file: files(resource)) {
                        if (isIgnorableDotOrDotDot(file, recursive, flags, skipdot)) continue;

                        byte[] fileBytes = getBytesInUTF8(file);
                        ByteList buf = createPath(base, fileBytes, enc);

                        if (recursive) {
                            if (fnmatch(STAR, 0, 1, fileBytes, 0, fileBytes.length, flags) != 0) continue;

                            ByteList resBuf = scheme != null ?  prepend(buf, scheme) : buf;
                            FileResource r = JRubyFile.createResource(runtime, cwd, decodePath(resBuf));
                            if (!r.isDirectory() || ".".equals(file) || "..".equals(file)) continue;

                            if (r.isSymLink()) {
                                if (!followSymlinks) continue;
                                if (ancestors.contains(runtime, r)) {
                                    // A trailing "***/" still matches the link, but the glob does not descend into it.
                                    if (matchDirOnly) {
                                        resBuf.append(SLASH);
                                        status = func.call(resBuf.getUnsafeBytes(), resBuf.begin(),
                                                resBuf.getRealSize(), enc, arg);
                                        if (status != 0) break;
                                    }
                                    continue;
                                }
                            }

                            final int len = buf.getRealSize();
                            buf.append(SLASH);
                            buf.append(path, ptr, end - ptr); // the recursive segment and the rest of the pattern
                            status = glob_helper(runtime, cwd, scheme, buf, buf.getBegin() + len, flags, func, arg,
                                    ancestors);
                            if (status != 0) break;
                        } else if (fnmatchBraces(magic, 0, magic.length, fileBytes, 0, fileBytes.length, flags)) {
                            boolean dirMatch = slashIndex == end - 1 &&
                                    JRubyFile.createResource(runtime, cwd, decodePath(buf)).isDirectory();
                            if (slashIndex == -1 || dirMatch) {  // found normal entry OR a dir that ends in '/'
                                if (scheme != null) buf = prepend(buf, scheme);
                                if (dirMatch) buf.append(SLASH);
                                status = func.call(buf.getUnsafeBytes(), buf.begin(), buf.getRealSize(), enc, arg);
                                if (status != 0) break;
                            } else {                             // more subdirs to process
                                links.add(buf);
                            }
                        }
                    }
                } while(false);

                if (!links.isEmpty()) {
                    for (ByteList link: links) {  // process matching directories found in this segment
                        if (status != 0) break;

                        String fullPath = decodePath(scheme != null ? prepend(link, scheme) : link);
                        if (JRubyFile.createResource(runtime, cwd, fullPath).isDirectory()) {
                            int linkSub = link.begin() + link.realSize();
                            link.append(path, slashIndex, end - slashIndex);
                            status = glob_helper(runtime, cwd, scheme, link, linkSub, flags, func, arg, ancestors);
                        }
                    }
                    break;
                }
            } else if (ancestors != null) {
                // Like CRuby, a directory reached through a plain segment is also on the path.
                FileResource resource = segmentDirectory(runtime, cwd, scheme, path, begin, ptr, enc);
                if (!resource.isDirectory()) break;
                ancestors = GlobDirectory.push(runtime, resource, ancestors);
            }
            ptr = slashIndex;
        }

        return status;
    }

    // The directory that the segment starting at ptr is matched in.
    private static FileResource segmentDirectory(Ruby runtime, String cwd, byte[] scheme, byte[] path,
                                                 int begin, int ptr, Encoding enc) {
        byte[] dir = begin == ptr ? new byte[] { '.' } : extract_path(path, begin, ptr);
        if (scheme != null) dir = prependScheme(scheme, dir, 0, dir.length);
        return JRubyFile.createResource(runtime, cwd, decodePath(dir, 0, dir.length, enc));
    }

    // Directories on the current traversal path (not every directory visited).
    // "***/" does not descend into a symlink to one of them.
    @CRuby(value = "glob_directory", file = "dir.c", note = "adds a real path fallback")
    private static class GlobDirectory {
        private final String path;
        private final FileStat stat;
        private final String realPath;
        private final GlobDirectory parent;

        private GlobDirectory(Ruby runtime, FileResource directory, GlobDirectory parent) {
            // Device and inode where POSIX is native, otherwise the path with symlinks resolved.
            this.path = directory.absolutePath();
            this.stat = usesStat(runtime) ? directory.stat() : null;
            this.realPath = stat == null ? realPath(directory) : null;
            this.parent = parent;
        }

        // A recursive segment's zero-depth match continues in the same directory, which is already on top.
        static GlobDirectory push(Ruby runtime, FileResource directory, GlobDirectory parent) {
            if (parent != null && parent.path.equals(directory.absolutePath())) return parent;

            return new GlobDirectory(runtime, directory, parent);
        }

        @CRuby(value = "glob_directory_seen", file = "dir.c")
        boolean contains(Ruby runtime, FileResource directory) {
            FileStat other = usesStat(runtime) ? directory.stat() : null;
            String otherPath = other == null ? realPath(directory) : null;

            for (GlobDirectory ancestor = this; ancestor != null; ancestor = ancestor.parent) {
                if (other != null ? ancestor.stat != null && ancestor.stat.isIdentical(other) :
                        otherPath.equals(ancestor.realPath)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean usesStat(Ruby runtime) {
            return !Platform.IS_WINDOWS && runtime.getPosix().isNative();
        }

        // File.getCanonicalPath does not resolve symlinks on Windows, but Path.toRealPath does.
        private static String realPath(FileResource directory) {
            try {
                return Paths.get(directory.absolutePath()).toRealPath().toString();
            } catch (IOException | InvalidPathException e) {
                return directory.canonicalPath();
            }
        }
    }

    private static boolean isIgnorableDotOrDotDot(String file, boolean recursive, int flags, boolean skipdot) {
        if (file.charAt(0) == '.') {
            int length = file.length();
            if (length == 1) return skipdot || recursive && (flags & FNM_DOTMATCH) == 0;
            return length == 2 && file.charAt(1) == '.';
        }

        return false;
    }

    private static ByteList createPath(byte[] base, byte[] segment, Encoding encoding) {
        ByteList buf = new ByteList(20);
        buf.setEncoding(encoding);
        buf.append(base);
        if (segment != null) {
            if (!isRoot(base)) buf.append(SLASH);
            buf.append(segment);
        }
        return buf;
    }

    // A binary path goes to the OS as its raw bytes, as in RubyFile.decodePath; other paths decode as characters.
    private static String decodePath(byte[] bytes, int begin, int length, Encoding enc) {
        return enc == ASCIIEncoding.INSTANCE ?
                RubyFile.decodeBinaryPath(bytes, begin, length) :
                new String(bytes, begin, length, enc.getCharset());
    }

    private static String decodePath(ByteList path) {
        return path.getEncoding() == ASCIIEncoding.INSTANCE ?
                RubyFile.decodeBinaryPath(path.unsafeBytes(), path.begin(), path.realSize()) :
                asJavaString(path);
    }

    private static byte[] getBytesInUTF8(final String str) {
        return RubyEncoding.encodeUTF8(str);
    }
}
