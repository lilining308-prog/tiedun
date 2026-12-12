/*
 * Copyright (C) 2026 liyan
 *
 * tiedun 铁盾 is licensed under Mulan PSL v2.
 * You can use this software according to the terms and conditions of
 * the Mulan PSL v2.
 * You may obtain a copy of Mulan PSL v2 at:
 *          http://license.coscl.org.cn/MulanPSL2
 * THIS SOFTWARE IS PROVIDED ON AN "AS IS" BASIS, WITHOUT WARRANTIES OF ANY KIND,
 * EITHER EXPRESS OR IMPLIED, INCLUDING BUT NOT NON-INFRINGEMENT,
 * MERCHANTABILITY OR FIT FOR A PARTICULAR PURPOSE.
 * See the Mulan PSL v2 for more details.
 *
 * SPDX-License-Identifier: MulanPSL-2.0
 */

/*
 * shell_engine.c —— 批量命令执行引擎（原生层）
 *
 * 职责：
 *   1. 单个进程一次性接收整批命令（脚本经 stdin 灌入），全部顺序执行；
 *   2. 带总截止时间采集合并输出（stdout+stderr），防管道互锁与输出失控；
 *   3. 将原始输出与退出码交还上层，由 BatchProtocol 按带随机数的标记
 *      切分逐条结果。
 *
 * 内存纪律：
 *   - 所有堆内存成对 malloc/free，错误路径统一 goto cleanup；
 *   - 输出缓冲设硬上限（MAX_OUTPUT），超限截断而不是无界增长；
 *   - realloc 失败保留原缓冲并整体失败释放，绝不泄漏。
 */

#include <jni.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define READ_CHUNK 4096
#define MAX_OUTPUT (1 << 20) /* 输出硬上限 1 MiB */

/* 运行状态（返回头第 1 个 int） */
#define ST_OK 0
#define ST_TIMEOUT 1
#define ST_SPAWN_FAIL 2
#define ST_IO_FAIL 3

typedef struct {
    char *data;
    size_t len;
    size_t cap;
} Buffer;

static long long now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (long long)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

/* 追加到缓冲；超出上限的部分静默丢弃（返回 0），仅内存失败返回 -1。 */
static int buffer_append(Buffer *b, const char *src, size_t n) {
    if (n == 0) return 0;
    if (b->len >= MAX_OUTPUT - 1) return 0;
    if (b->len + n > MAX_OUTPUT - 1) n = (MAX_OUTPUT - 1) - b->len;
    if (b->len + n + 1 > b->cap) {
        size_t cap = b->cap ? b->cap : READ_CHUNK;
        while (cap < b->len + n + 1) {
            if (cap >= MAX_OUTPUT) { cap = MAX_OUTPUT; break; }
            cap *= 2;
        }
        char *p = (char *)realloc(b->data, cap);
        if (!p) return -1;
        b->data = p;
        b->cap = cap;
    }
    memcpy(b->data + b->len, src, n);
    b->len += n;
    b->data[b->len] = '\0';
    return 0;
}

static void buffer_free(Buffer *b) {
    if (b->data) free(b->data);
    b->data = NULL;
    b->len = 0;
    b->cap = 0;
}

/*
 * 在一个子进程内执行整批脚本：
 *   argv    —— shell 路径向量，如 {"su","-c","sh"}；必须以 NULL 结尾
 *   script  —— 批量脚本（由上层按标记协议生成）
 *   timeout —— 总截止毫秒
 *   out     —— 合并输出（stdout+stderr）
 *   exit_code —— 子进程退出码（仅 ST_OK 时有效；-2 表示被信号杀死）
 * 返回 ST_*。
 */
static int run_shell(char *const argv[], const char *script, int timeout_ms,
                     Buffer *out, int *exit_code) {
    int in_pipe[2] = {-1, -1};
    int out_pipe[2] = {-1, -1};
    pid_t pid = -1;
    int rc = ST_IO_FAIL;
    size_t script_len = strlen(script);
    size_t written = 0;
    int eof_sent = 0;
    long long deadline = now_ms() + (timeout_ms > 0 ? timeout_ms : 15000);

    if (pipe(in_pipe) != 0) return ST_SPAWN_FAIL;
    if (pipe(out_pipe) != 0) {
        close(in_pipe[0]);
        close(in_pipe[1]);
        return ST_SPAWN_FAIL;
    }

    pid = fork();
    if (pid < 0) {
        rc = ST_SPAWN_FAIL;
        goto cleanup;
    }
    if (pid == 0) {
        /* 子进程：管道接好 stdio 后 exec shell */
        dup2(in_pipe[0], STDIN_FILENO);
        dup2(out_pipe[1], STDOUT_FILENO);
        dup2(out_pipe[1], STDERR_FILENO);
        close(in_pipe[0]);
        close(in_pipe[1]);
        close(out_pipe[0]);
        close(out_pipe[1]);
        execvp(argv[0], argv);
        _exit(127);
    }

    /* 父进程：只留写端与读端 */
    close(in_pipe[0]);
    in_pipe[0] = -1;
    close(out_pipe[1]);
    out_pipe[1] = -1;
    fcntl(in_pipe[1], F_SETFL, O_NONBLOCK);
    fcntl(out_pipe[0], F_SETFL, O_NONBLOCK);

    while (1) {
        long long remain = deadline - now_ms();
        if (remain <= 0) {
            rc = ST_TIMEOUT;
            goto cleanup;
        }
        struct pollfd fds[2];
        int idx_out = 0, idx_in = -1;
        fds[0].fd = out_pipe[0];
        fds[0].events = POLLIN;
        fds[0].revents = 0;
        int nfds = 1;
        if (!eof_sent) {
            fds[1].fd = in_pipe[1];
            fds[1].events = POLLOUT;
            fds[1].revents = 0;
            idx_in = 1;
            nfds = 2;
        }
        int wait_ms = (int)(remain > 1000 ? 1000 : remain);
        int pr = poll(fds, (nfds_t)nfds, wait_ms);
        if (pr < 0) {
            if (errno == EINTR) continue;
            rc = ST_IO_FAIL;
            goto cleanup;
        }

        /* 写端：灌入脚本，写完即关（子进程读到 EOF 自然收尾） */
        if (idx_in >= 0 && (fds[idx_in].revents & POLLOUT) && !eof_sent) {
            ssize_t w = write(in_pipe[1], script + written, script_len - written);
            if (w > 0) {
                written += (size_t)w;
            } else if (w < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR) {
                /* 写失败按灌完处理，让子进程以 EOF 收尾 */
                written = script_len;
            }
            if (written >= script_len) {
                close(in_pipe[1]);
                in_pipe[1] = -1;
                eof_sent = 1;
            }
        }

        /* 读端：排空输出直到 EOF */
        if (fds[idx_out].revents & (POLLIN | POLLHUP | POLLERR)) {
            char chunk[READ_CHUNK];
            ssize_t n;
            int got = 0;
            while ((n = read(out_pipe[0], chunk, sizeof chunk)) > 0) {
                got = 1;
                if (buffer_append(out, chunk, (size_t)n) != 0) {
                    rc = ST_IO_FAIL;
                    goto cleanup;
                }
            }
            if (n == 0) break; /* EOF：子进程收尾 */
            if (!got && (fds[idx_out].revents & (POLLHUP | POLLERR))) break;
        }
    }

    rc = ST_OK;

cleanup:
    if (in_pipe[0] >= 0) close(in_pipe[0]);
    if (in_pipe[1] >= 0) close(in_pipe[1]);
    if (out_pipe[0] >= 0) close(out_pipe[0]);
    if (out_pipe[1] >= 0) close(out_pipe[1]);
    if (pid > 0) {
        if (rc == ST_TIMEOUT) kill(pid, SIGKILL);
        int wstatus = 0;
        if (waitpid(pid, &wstatus, 0) > 0 && rc == ST_OK) {
            if (WIFEXITED(wstatus)) {
                *exit_code = WEXITSTATUS(wstatus);
            } else {
                *exit_code = -2;
            }
        }
    }
    return rc;
}

/*
 * JNI 入口：执行一批命令。
 *   argv       —— shell 向量，如 ["su","-c","sh"]
 *   script     —— 批量脚本字节（UTF-8）
 *   timeoutMs  —— 总截止毫秒
 * 返回字节数组：前 4 字节 = 运行状态(ST_*)，次 4 字节 = 退出码，
 * 其余 = 合并输出原文；引擎级失败（无法创建缓冲等）返回 null。
 */
JNIEXPORT jbyteArray JNICALL
Java_com_lilining_lockescape_NativeEngine_execBatch(
        JNIEnv *env, jclass clazz, jobjectArray jargv, jbyteArray jscript, jint timeoutMs) {
    (void)clazz;
    jbyteArray result = NULL;
    char **argv = NULL;
    char *script = NULL;
    Buffer out;
    out.data = NULL;
    out.len = 0;
    out.cap = 0;

    jsize argc = (*env)->GetArrayLength(env, jargv);
    jsize slen = jscript ? (*env)->GetArrayLength(env, jscript) : 0;
    if (argc <= 0 || slen <= 0) return NULL;

    /* argv：逐个复制成 C 字符串（成对释放） */
    argv = (char **)calloc((size_t)argc + 1, sizeof(char *));
    if (!argv) return NULL;
    for (jsize i = 0; i < argc; i++) {
        jstring jarg = (jstring)(*env)->GetObjectArrayElement(env, jargv, i);
        if (!jarg) goto cleanup;
        const char *utf = (*env)->GetStringUTFChars(env, jarg, NULL);
        if (!utf) {
            (*env)->DeleteLocalRef(env, jarg);
            goto cleanup;
        }
        argv[i] = strdup(utf);
        (*env)->ReleaseStringUTFChars(env, jarg, utf);
        (*env)->DeleteLocalRef(env, jarg);
        if (!argv[i]) goto cleanup;
    }
    argv[argc] = NULL;

    /* 脚本：复制为 C 字符串 */
    script = (char *)malloc((size_t)slen + 1);
    if (!script) goto cleanup;
    (*env)->GetByteArrayRegion(env, jscript, 0, slen, (jbyte *)script);
    if ((*env)->ExceptionCheck(env)) goto cleanup;
    script[slen] = '\0';

    int exit_code = -1;
    int status = run_shell(argv, script, (int)timeoutMs, &out, &exit_code);

    /* 返回：状态(4B) + 退出码(4B) + 输出 */
    jsize total = 8 + (jsize)out.len;
    result = (*env)->NewByteArray(env, total);
    if (result) {
        int header[2];
        header[0] = status;
        header[1] = exit_code;
        (*env)->SetByteArrayRegion(env, result, 0, 8, (const jbyte *)header);
        if (out.len > 0) {
            (*env)->SetByteArrayRegion(env, result, 8, (jsize)out.len, (const jbyte *)out.data);
        }
    }

cleanup:
    if (argv) {
        for (jsize i = 0; i < argc; i++) free(argv[i]);
        free(argv);
    }
    free(script);
    buffer_free(&out);
    return result;
}
