// Small bridge to PDFium (Google's PDF engine, the one inside Chrome and Android).
// Used for: reading page text in the right column order, reading the book's bookmarks,
// and copying pages into a new PDF. All of it runs natively, outside the app's memory limit,
// and copes with damaged files that PDFBox has to scan in full.
#include <jni.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/stat.h>
#include <stdio.h>
#include <stdint.h>
#include <math.h>
#include "fpdfview.h"
#include "fpdf_text.h"
#include "fpdf_doc.h"
#include "fpdf_ppo.h"
#include "fpdf_save.h"
#include "fpdf_edit.h"
#include "fpdf_annot.h"

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static int inited = 0;

typedef struct {
    int fd;
    FPDF_FILEACCESS acc;
    FPDF_DOCUMENT doc;
} Doc;

static int get_block(void* param, unsigned long pos, unsigned char* buf, unsigned long size) {
    int fd = *(int*)param;
    unsigned long done = 0;
    while (done < size) {
        ssize_t n = pread(fd, buf + done, size - done, (off_t)(pos + done));
        if (n <= 0) return 0;
        done += (unsigned long)n;
    }
    return 1;
}

// ---- growable UTF-16 buffer ----
typedef struct { jchar* p; size_t n, cap; } Buf;
static int buf_grow(Buf* b, size_t extra) {
    if (b->n + extra <= b->cap) return 1;
    size_t cap = b->cap ? b->cap : 1024;
    while (cap < b->n + extra) cap *= 2;
    jchar* p = (jchar*)realloc(b->p, cap * sizeof(jchar));
    if (!p) return 0;
    b->p = p; b->cap = cap; return 1;
}
static void buf_add(Buf* b, const jchar* s, size_t n) { if (n && buf_grow(b, n)) { memcpy(b->p + b->n, s, n * sizeof(jchar)); b->n += n; } }
static void buf_ascii(Buf* b, const char* s) { size_t n = strlen(s); if (buf_grow(b, n)) { for (size_t i = 0; i < n; i++) b->p[b->n++] = (jchar)(unsigned char)s[i]; } }
static const jchar EMPTY[1] = {0};
static jstring buf_string(JNIEnv* env, Buf* b) { jstring s = (*env)->NewString(env, b->p ? b->p : EMPTY, (jsize)b->n); free(b->p); return s; }

JNIEXPORT jlong JNICALL Java_com_makitian_aipdf_Pdfium_nOpen(JNIEnv* env, jclass cls, jint fd) {
    pthread_mutex_lock(&lock);
    if (!inited) { FPDF_InitLibrary(); inited = 1; }
    Doc* d = (Doc*)calloc(1, sizeof(Doc));
    struct stat st;
    d->fd = dup(fd);
    if (d->fd < 0 || fstat(d->fd, &st) != 0 || st.st_size <= 0) {
        if (d->fd >= 0) close(d->fd);
        free(d); pthread_mutex_unlock(&lock); return 0;
    }
    d->acc.m_FileLen = (unsigned long)st.st_size;
    d->acc.m_GetBlock = get_block;
    d->acc.m_Param = &d->fd;
    d->doc = FPDF_LoadCustomDocument(&d->acc, NULL);
    if (!d->doc) { close(d->fd); free(d); d = NULL; }
    pthread_mutex_unlock(&lock);
    return (jlong)(intptr_t)d;
}

JNIEXPORT void JNICALL Java_com_makitian_aipdf_Pdfium_nClose(JNIEnv* env, jclass cls, jlong h) {
    Doc* d = (Doc*)(intptr_t)h;
    if (!d) return;
    pthread_mutex_lock(&lock);
    FPDF_CloseDocument(d->doc);
    close(d->fd);
    free(d);
    pthread_mutex_unlock(&lock);
}

// A document property such as "Title" (null if empty).
JNIEXPORT jstring JNICALL Java_com_makitian_aipdf_Pdfium_nMeta(JNIEnv* env, jclass cls, jlong h, jstring tag) {
    Doc* d = (Doc*)(intptr_t)h;
    if (!d || !tag) return NULL;
    const char* t = (*env)->GetStringUTFChars(env, tag, NULL);
    if (!t) return NULL;
    jstring out = NULL;
    pthread_mutex_lock(&lock);
    unsigned long len = FPDF_GetMetaText(d->doc, t, NULL, 0);
    if (len > 2 && len < 4096) {
        unsigned short* buf = (unsigned short*)malloc(len);
        if (buf) {
            FPDF_GetMetaText(d->doc, t, buf, len);
            out = (*env)->NewString(env, (const jchar*)buf, (jsize)(len / 2 - 1));
            free(buf);
        }
    }
    pthread_mutex_unlock(&lock);
    (*env)->ReleaseStringUTFChars(env, tag, t);
    return out;
}

JNIEXPORT jint JNICALL Java_com_makitian_aipdf_Pdfium_nCount(JNIEnv* env, jclass cls, jlong h) {
    Doc* d = (Doc*)(intptr_t)h;
    if (!d) return 0;
    pthread_mutex_lock(&lock);
    int n = FPDF_GetPageCount(d->doc);
    pthread_mutex_unlock(&lock);
    return n;
}

static void add_bounded(Buf* b, FPDF_TEXTPAGE tp, double l, double t, double r, double bo) {
    int len = FPDFText_GetBoundedText(tp, l, t, r, bo, NULL, 0);
    if (len <= 0) return;
    unsigned short* tmp = (unsigned short*)malloc((size_t)(len + 1) * sizeof(unsigned short));
    if (!tmp) return;
    int got = FPDFText_GetBoundedText(tp, l, t, r, bo, tmp, len + 1);
    if (got > len) got = len;
    if (got > 0) buf_add(b, (const jchar*)tmp, (size_t)got);
    free(tmp);
}

// Page text. Two-column pages are read column by column (left, then right) instead of line by line across.
JNIEXPORT jstring JNICALL Java_com_makitian_aipdf_Pdfium_nText(JNIEnv* env, jclass cls, jlong h, jint index) {
    Doc* d = (Doc*)(intptr_t)h;
    if (!d) return NULL;
    Buf b = {0};
    pthread_mutex_lock(&lock);
    FPDF_PAGE page = FPDF_LoadPage(d->doc, index);
    if (page) {
        FPDF_TEXTPAGE tp = FPDFText_LoadPage(page);
        if (tp) {
            int n = FPDFText_CountChars(tp);
            double w = FPDF_GetPageWidthF(page), ht = FPDF_GetPageHeightF(page);
            // Two columns only if a real empty gap runs down the page: no letters inside a narrow band
            // around the split line. Full-width lines and tables-in-prose always have letters there.
            double gutter = -1; int bestCross = n + 1;
            // each letter's left and right edge, asked for once (they're looked at for 21 possible split lines)
            double* edge = n > 300 && w > 0 ? (double*)malloc((size_t)n * 2 * sizeof(double)) : NULL;
            if (edge) {
                for (int i = 0; i < n; i++) {
                    double bo, t;
                    if (!FPDFText_GetCharBox(tp, i, &edge[i * 2], &edge[i * 2 + 1], &bo, &t)) edge[i * 2] = edge[i * 2 + 1] = 0;
                }
                double band = w * 0.012 > 4 ? w * 0.012 : 4;
                for (int k = 40; k <= 60; k += 1) {
                    double x = w * k / 100.0;
                    int cross = 0, left = 0, right = 0;
                    for (int i = 0; i < n; i++) {
                        double l = edge[i * 2], r = edge[i * 2 + 1];
                        if (r - l <= 0) continue;
                        if (l < x + band && r > x - band) cross++; else if (r <= x) left++; else right++;
                    }
                    if (cross < bestCross && left > n / 5 && right > n / 5) { bestCross = cross; gutter = x; }
                }
                free(edge);
            }
            if (gutter > 0 && bestCross <= n / 100) {
                // generous vertical bounds: some PDFs place text slightly outside the page box
                add_bounded(&b, tp, -10, ht + 10, gutter, -10);
                buf_ascii(&b, "\n");
                add_bounded(&b, tp, gutter, ht + 10, w + 10, -10);
            } else if (n > 0) {
                unsigned short* tmp = (unsigned short*)malloc((size_t)(n + 1) * sizeof(unsigned short));
                if (tmp) {
                    int got = FPDFText_GetText(tp, 0, n, tmp);
                    if (got > 0) buf_add(&b, (const jchar*)tmp, (size_t)(got - 1));
                    free(tmp);
                }
            }
            FPDFText_ClosePage(tp);
        }
        FPDF_ClosePage(page);
    }
    pthread_mutex_unlock(&lock);
    return buf_string(env, &b);
}

static void walk(FPDF_DOCUMENT doc, FPDF_BOOKMARK parent, int depth, Buf* b, int* count) {
    if (depth > 8) return;
    for (FPDF_BOOKMARK bm = FPDFBookmark_GetFirstChild(doc, parent); bm && *count < 20000; bm = FPDFBookmark_GetNextSibling(doc, bm)) {
        (*count)++;
        FPDF_DEST dest = FPDFBookmark_GetDest(doc, bm);
        if (!dest) { FPDF_ACTION a = FPDFBookmark_GetAction(bm); if (a) dest = FPDFAction_GetDest(doc, a); }
        int page = dest ? FPDFDest_GetDestPageIndex(doc, dest) : -1;
        unsigned long bytes = FPDFBookmark_GetTitle(bm, NULL, 0);
        char num[32];
        snprintf(num, sizeof num, "%d\t%d\t", depth, page);
        buf_ascii(b, num);
        if (bytes > 2) {
            unsigned short* t = (unsigned short*)malloc(bytes);
            if (t) {
                FPDFBookmark_GetTitle(bm, t, bytes);
                size_t chars = bytes / 2 - 1;
                for (size_t i = 0; i < chars; i++) if (t[i] == '\t' || t[i] == '\n' || t[i] == '\r') t[i] = ' ';
                buf_add(b, (const jchar*)t, chars);
                free(t);
            }
        }
        buf_ascii(b, "\n");
        walk(doc, bm, depth + 1, b, count);
    }
}

// The book's bookmarks as lines of "depth<TAB>pageIndex<TAB>title".
JNIEXPORT jstring JNICALL Java_com_makitian_aipdf_Pdfium_nOutline(JNIEnv* env, jclass cls, jlong h) {
    Doc* d = (Doc*)(intptr_t)h;
    if (!d) return NULL;
    Buf b = {0};
    int count = 0;
    pthread_mutex_lock(&lock);
    walk(d->doc, NULL, 0, &b, &count);
    pthread_mutex_unlock(&lock);
    return buf_string(env, &b);
}

typedef struct { FPDF_FILEWRITE fw; int fd; int err; } Writer;
static int write_block(FPDF_FILEWRITE* self, const void* data, unsigned long size) {
    Writer* w = (Writer*)self;
    const unsigned char* p = (const unsigned char*)data;
    unsigned long done = 0;
    while (done < size) {
        ssize_t n = write(w->fd, p + done, size - done);
        if (n <= 0) { w->err = 1; return 0; }
        done += (unsigned long)n;
    }
    return 1;
}

// Copies pages ("1-50,60" or null for all) into a new PDF written to outFd.
JNIEXPORT jboolean JNICALL Java_com_makitian_aipdf_Pdfium_nExport(JNIEnv* env, jclass cls, jlong h, jstring range, jint outFd) {
    Doc* d = (Doc*)(intptr_t)h;
    if (!d) return JNI_FALSE;
    const char* r = range ? (*env)->GetStringUTFChars(env, range, NULL) : NULL;
    Writer w; memset(&w, 0, sizeof w);
    w.fw.version = 1; w.fw.WriteBlock = write_block; w.fd = outFd;
    int ok = 0;
    pthread_mutex_lock(&lock);
    if (!r) {
        ok = FPDF_SaveAsCopy(d->doc, &w.fw, FPDF_NO_INCREMENTAL);
    } else {
        FPDF_DOCUMENT out = FPDF_CreateNewDocument();
        if (out) {
            ok = FPDF_ImportPages(out, d->doc, r, 0) && FPDF_SaveAsCopy(out, &w.fw, FPDF_NO_INCREMENTAL);
            FPDF_CloseDocument(out);
        }
    }
    pthread_mutex_unlock(&lock);
    if (r) (*env)->ReleaseStringUTFChars(env, range, r);
    return (ok && !w.err) ? JNI_TRUE : JNI_FALSE;
}

// ---- reading view: every character with its box, and the page's links ----

// Relative page position (0..1, top-left origin, as the page is shown) of a point in PDF page space.
static void to_rel(FPDF_PAGE page, double x, double y, float* rx, float* ry) {
    int dx = 0, dy = 0;
    FPDF_PageToDevice(page, 0, 0, 10000, 10000, 0, x, y, &dx, &dy);
    *rx = dx / 10000.0f; *ry = dy / 10000.0f;
}

// For each character: its Unicode value, then left, top, right, bottom (relative). No box: -1s.
JNIEXPORT jfloatArray JNICALL Java_com_makitian_aipdf_Pdfium_nChars(JNIEnv* env, jclass cls, jlong h, jint index) {
    Doc* d = (Doc*)(intptr_t)h;
    if (!d) return NULL;
    jfloatArray out = NULL;
    pthread_mutex_lock(&lock);
    FPDF_PAGE page = FPDF_LoadPage(d->doc, index);
    if (page) {
        FPDF_TEXTPAGE tp = FPDFText_LoadPage(page);
        if (tp) {
            int n = FPDFText_CountChars(tp);
            if (n < 0) n = 0;
            float* v = (float*)malloc((size_t)(n * 5 + 1) * sizeof(float));
            if (v) {
                for (int i = 0; i < n; i++) {
                    float* c = v + i * 5;
                    c[0] = (float)FPDFText_GetUnicode(tp, i);
                    double l, r, bo, t;
                    if (FPDFText_GetCharBox(tp, i, &l, &r, &bo, &t) && r > l) {
                        float x1, y1, x2, y2;
                        to_rel(page, l, t, &x1, &y1); to_rel(page, r, bo, &x2, &y2);
                        c[1] = x1 < x2 ? x1 : x2; c[2] = y1 < y2 ? y1 : y2;
                        c[3] = x1 < x2 ? x2 : x1; c[4] = y1 < y2 ? y2 : y1;
                    } else { c[1] = c[2] = c[3] = c[4] = -1; }
                }
                out = (*env)->NewFloatArray(env, n * 5);
                if (out) (*env)->SetFloatArrayRegion(env, out, 0, n * 5, v);
                free(v);
            }
            FPDFText_ClosePage(tp);
        }
        FPDF_ClosePage(page);
    }
    pthread_mutex_unlock(&lock);
    return out;
}

// Links on a page, one per line: "left top right bottom<TAB>P<TAB>page index" or "...<TAB>U<TAB>web address".
JNIEXPORT jstring JNICALL Java_com_makitian_aipdf_Pdfium_nLinks(JNIEnv* env, jclass cls, jlong h, jint index) {
    Doc* d = (Doc*)(intptr_t)h;
    if (!d) return NULL;
    Buf b = {0};
    pthread_mutex_lock(&lock);
    FPDF_PAGE page = FPDF_LoadPage(d->doc, index);
    if (page) {
        int pos = 0; FPDF_LINK link; int count = 0;
        while (count < 2000 && FPDFLink_Enumerate(page, &pos, &link)) {
            count++;
            FS_RECTF rc;
            if (!FPDFLink_GetAnnotRect(link, &rc)) continue;
            int target = -1; char uri[1024]; uri[0] = 0;
            FPDF_DEST dest = FPDFLink_GetDest(d->doc, link);
            if (dest) target = FPDFDest_GetDestPageIndex(d->doc, dest);
            else {
                FPDF_ACTION a = FPDFLink_GetAction(link);
                if (a) {
                    unsigned long t = FPDFAction_GetType(a);
                    if (t == PDFACTION_GOTO) { FPDF_DEST ad = FPDFAction_GetDest(d->doc, a); if (ad) target = FPDFDest_GetDestPageIndex(d->doc, ad); }
                    else if (t == PDFACTION_URI) {
                        unsigned long len = FPDFAction_GetURIPath(d->doc, a, uri, sizeof(uri));
                        if (len == 0 || len > sizeof(uri)) uri[0] = 0;
                    }
                }
            }
            if (target < 0 && !uri[0]) continue;
            float x1, y1, x2, y2;
            to_rel(page, rc.left, rc.top, &x1, &y1); to_rel(page, rc.right, rc.bottom, &x2, &y2);
            char line[1200];
            if (target >= 0) snprintf(line, sizeof(line), "%f %f %f %f\tP\t%d\n", x1 < x2 ? x1 : x2, y1 < y2 ? y1 : y2, x1 < x2 ? x2 : x1, y1 < y2 ? y2 : y1, target);
            else {
                for (char* q = uri; *q; q++) if (*q == '\t' || *q == '\n' || *q == '\r') *q = ' ';
                snprintf(line, sizeof(line), "%f %f %f %f\tU\t%s\n", x1 < x2 ? x1 : x2, y1 < y2 ? y1 : y2, x1 < x2 ? x2 : x1, y1 < y2 ? y2 : y1, uri);
            }
            buf_ascii(&b, line);
        }
        FPDF_ClosePage(page);
    }
    pthread_mutex_unlock(&lock);
    return buf_string(env, &b);
}


// ---- text lines with their font size (finding chapter titles printed in large type) ----
// One line per text line: "<largest font size>\t<text>\n".
JNIEXPORT jstring JNICALL Java_com_makitian_aipdf_Pdfium_nLines(JNIEnv* env, jclass cls, jlong h, jint index) {
    Doc* d = (Doc*)(intptr_t)h;
    if (!d) return NULL;
    Buf b = {0};
    pthread_mutex_lock(&lock);
    FPDF_PAGE page = FPDF_LoadPage(d->doc, index);
    if (page) {
        FPDF_TEXTPAGE tp = FPDFText_LoadPage(page);
        if (tp) {
            int n = FPDFText_CountChars(tp);
            jchar line[400]; int len = 0; double big = 0;
            for (int i = 0; i <= n; i++) {
                unsigned int c = i < n ? FPDFText_GetUnicode(tp, i) : '\n';
                if (c == '\n' || c == '\r' || len >= 399) {
                    if (len > 0) {
                        char num[32]; snprintf(num, sizeof num, "%.1f\t", big);
                        buf_ascii(&b, num); buf_add(&b, line, (size_t)len); buf_ascii(&b, "\n");
                    }
                    len = 0; big = 0;
                    if (c == '\n' || c == '\r') continue;
                }
                if (c < 0x20 || c > 0xFFFF) c = ' ';
                line[len++] = (jchar)c;
                double fs = FPDFText_GetFontSize(tp, i);
                if (fs > big) big = fs;
            }
            FPDFText_ClosePage(tp);
        }
        FPDF_ClosePage(page);
    }
    pthread_mutex_unlock(&lock);
    return buf_string(env, &b);
}

// ---- export with your notes drawn in: a new document (some pages) or the book itself, then drawing, then saving ----
typedef struct { FPDF_DOCUMENT doc; int own; } Out;

JNIEXPORT jlong JNICALL Java_com_makitian_aipdf_Pdfium_nOutBegin(JNIEnv* env, jclass cls, jlong h, jstring range) {
    Doc* d = (Doc*)(intptr_t)h;
    if (!d) return 0;
    Out* o = (Out*)calloc(1, sizeof(Out));
    if (!o) return 0;
    pthread_mutex_lock(&lock);
    if (!range) { o->doc = d->doc; o->own = 0; }
    else {
        const char* r = (*env)->GetStringUTFChars(env, range, NULL);
        o->doc = FPDF_CreateNewDocument(); o->own = 1;
        if (o->doc && !FPDF_ImportPages(o->doc, d->doc, r, 0)) { FPDF_CloseDocument(o->doc); o->doc = NULL; }
        (*env)->ReleaseStringUTFChars(env, range, r);
    }
    pthread_mutex_unlock(&lock);
    if (!o->doc) { free(o); return 0; }
    return (jlong)(intptr_t)o;
}

static void to_page(FPDF_PAGE page, float rx, float ry, double* px, double* py) {
    FPDF_DeviceToPage(page, 0, 0, 10000, 10000, 0, (int)(rx * 10000), (int)(ry * 10000), px, py);
}

// Draws one page's notes. Strokes: lens[k] points each in pts (x,y pairs, relative), colors ARGB, widths relative to page width.
// Boxes: 4 numbers each (left, top, right, bottom, relative) with boxColors. Notes: icon at (x,y) with text.
JNIEXPORT jboolean JNICALL Java_com_makitian_aipdf_Pdfium_nOutDraw(JNIEnv* env, jclass cls, jlong oh, jint index,
        jintArray lens, jintArray colors, jfloatArray widths, jfloatArray pts, jfloatArray boxes, jintArray boxColors,
        jfloatArray noteXY, jobjectArray notes) {
    Out* o = (Out*)(intptr_t)oh;
    if (!o) return JNI_FALSE;
    pthread_mutex_lock(&lock);
    FPDF_PAGE page = FPDF_LoadPage(o->doc, index);
    if (!page) { pthread_mutex_unlock(&lock); return JNI_FALSE; }
    double pw = FPDF_GetPageWidthF(page);
    jsize ns = lens ? (*env)->GetArrayLength(env, lens) : 0;
    if (ns > 0) {
        jint* L = (*env)->GetIntArrayElements(env, lens, NULL);
        jint* C = (*env)->GetIntArrayElements(env, colors, NULL);
        jfloat* W = (*env)->GetFloatArrayElements(env, widths, NULL);
        jfloat* P = (*env)->GetFloatArrayElements(env, pts, NULL);
        int at = 0;
        for (int k = 0; k < ns; k++) {
            int cnt = L[k];
            if (cnt >= 2) {
                double x, y;
                to_page(page, P[at * 2], P[at * 2 + 1], &x, &y);
                FPDF_PAGEOBJECT path = FPDFPageObj_CreateNewPath((float)x, (float)y);
                for (int j = 1; j < cnt; j++) { to_page(page, P[(at + j) * 2], P[(at + j) * 2 + 1], &x, &y); FPDFPath_LineTo(path, (float)x, (float)y); }
                unsigned int c = (unsigned int)C[k];
                FPDFPageObj_SetStrokeColor(path, (c >> 16) & 255, (c >> 8) & 255, c & 255, (c >> 24) & 255);
                FPDFPageObj_SetStrokeWidth(path, (float)(W[k] * pw));
                FPDFPageObj_SetLineCap(path, FPDF_LINECAP_ROUND);
                FPDFPageObj_SetLineJoin(path, FPDF_LINEJOIN_ROUND);
                FPDFPath_SetDrawMode(path, FPDF_FILLMODE_NONE, 1);
                FPDFPage_InsertObject(page, path);
            }
            at += cnt;
        }
        (*env)->ReleaseIntArrayElements(env, lens, L, JNI_ABORT); (*env)->ReleaseIntArrayElements(env, colors, C, JNI_ABORT);
        (*env)->ReleaseFloatArrayElements(env, widths, W, JNI_ABORT); (*env)->ReleaseFloatArrayElements(env, pts, P, JNI_ABORT);
    }
    jsize nb = boxes ? (*env)->GetArrayLength(env, boxes) / 4 : 0;
    if (nb > 0) {
        jfloat* B = (*env)->GetFloatArrayElements(env, boxes, NULL);
        jint* BC = (*env)->GetIntArrayElements(env, boxColors, NULL);
        for (int k = 0; k < nb; k++) {
            double x1, y1, x2, y2;
            to_page(page, B[k * 4], B[k * 4 + 1], &x1, &y1); to_page(page, B[k * 4 + 2], B[k * 4 + 3], &x2, &y2);
            double l = x1 < x2 ? x1 : x2, bo = y1 < y2 ? y1 : y2;
            FPDF_PAGEOBJECT rc = FPDFPageObj_CreateNewRect((float)l, (float)bo, (float)fabs(x2 - x1), (float)fabs(y2 - y1));
            unsigned int c = (unsigned int)BC[k];
            FPDFPageObj_SetFillColor(rc, (c >> 16) & 255, (c >> 8) & 255, c & 255, (c >> 24) & 255);
            FPDFPath_SetDrawMode(rc, FPDF_FILLMODE_WINDING, 0);
            FPDFPage_InsertObject(page, rc);
        }
        (*env)->ReleaseFloatArrayElements(env, boxes, B, JNI_ABORT); (*env)->ReleaseIntArrayElements(env, boxColors, BC, JNI_ABORT);
    }
    jsize nn = notes ? (*env)->GetArrayLength(env, notes) : 0;
    if (nn > 0) {
        jfloat* N = (*env)->GetFloatArrayElements(env, noteXY, NULL);
        for (int k = 0; k < nn; k++) {
            jstring js = (jstring)(*env)->GetObjectArrayElement(env, notes, k);
            if (!js) continue;
            double x, y; to_page(page, N[k * 2], N[k * 2 + 1], &x, &y);
            FPDF_ANNOTATION an = FPDFPage_CreateAnnot(page, FPDF_ANNOT_TEXT);
            if (an) {
                FS_RECTF r; r.left = (float)x; r.right = (float)x + 20; r.top = (float)y; r.bottom = (float)y - 20;
                FPDFAnnot_SetRect(an, &r);
                FPDFAnnot_SetColor(an, FPDFANNOT_COLORTYPE_Color, 255, 109, 0, 255);
                jsize len = (*env)->GetStringLength(env, js);
                unsigned short* w = (unsigned short*)calloc((size_t)len + 1, sizeof(unsigned short));
                if (w) {
                    (*env)->GetStringRegion(env, js, 0, len, (jchar*)w);
                    FPDFAnnot_SetStringValue(an, "Contents", (FPDF_WIDESTRING)w);
                    free(w);
                }
                FPDFPage_CloseAnnot(an);
            }
            (*env)->DeleteLocalRef(env, js);
        }
        (*env)->ReleaseFloatArrayElements(env, noteXY, N, JNI_ABORT);
    }
    int ok = FPDFPage_GenerateContent(page);
    FPDF_ClosePage(page);
    pthread_mutex_unlock(&lock);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_makitian_aipdf_Pdfium_nOutSave(JNIEnv* env, jclass cls, jlong oh, jint outFd) {
    Out* o = (Out*)(intptr_t)oh;
    if (!o) return JNI_FALSE;
    Writer w; memset(&w, 0, sizeof w);
    w.fw.version = 1; w.fw.WriteBlock = write_block; w.fd = outFd;
    pthread_mutex_lock(&lock);
    int ok = FPDF_SaveAsCopy(o->doc, &w.fw, FPDF_NO_INCREMENTAL);
    pthread_mutex_unlock(&lock);
    return (ok && !w.err) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_makitian_aipdf_Pdfium_nOutClose(JNIEnv* env, jclass cls, jlong oh) {
    Out* o = (Out*)(intptr_t)oh;
    if (!o) return;
    pthread_mutex_lock(&lock);
    if (o->own && o->doc) FPDF_CloseDocument(o->doc);
    pthread_mutex_unlock(&lock);
    free(o);
}
