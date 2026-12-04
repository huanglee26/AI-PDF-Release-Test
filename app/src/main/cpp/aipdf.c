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
#include "fpdfview.h"
#include "fpdf_text.h"
#include "fpdf_doc.h"
#include "fpdf_ppo.h"
#include "fpdf_save.h"
#include "fpdf_edit.h"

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
            if (n > 300 && w > 0) {
                double band = w * 0.012 > 4 ? w * 0.012 : 4;
                for (int k = 40; k <= 60; k += 1) {
                    double x = w * k / 100.0;
                    int cross = 0, left = 0, right = 0;
                    for (int i = 0; i < n; i++) {
                        double l, r, bo, t;
                        if (!FPDFText_GetCharBox(tp, i, &l, &r, &bo, &t) || r - l <= 0) continue;
                        if (l < x + band && r > x - band) cross++; else if (r <= x) left++; else right++;
                    }
                    if (cross < bestCross && left > n / 5 && right > n / 5) { bestCross = cross; gutter = x; }
                }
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
