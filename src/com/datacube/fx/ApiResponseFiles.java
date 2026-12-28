package com.datacube.fx;

import com.datacube.export.SafeResultFilePublisher;
import com.datacube.httpdebug.runtime.ResponseContent;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import static com.datacube.fx.OpsUi.*;

/** An explicit disk operation on an existing receipt. There is no transport or request in this path. */
final class ApiResponseFiles {
    interface Dialogs {
        Path chooseFile(String suggestion);
        boolean replace(Path target);
    }

    private final OpsPage page;
    private final Dialogs dialogs;
    private boolean prompting;

    ApiResponseFiles(OpsPage page, Dialogs dialogs) {
        this.page = page;
        this.dialogs = dialogs != null ? dialogs : new Dialogs() {
            public Path chooseFile(String suggestion) {
                return choose(page,"另存响应原始字节 · 仅保存到可信位置",suggestion);
            }
            public boolean replace(Path target) {
                return confirm(page,"确认覆盖已有文件","即将用响应原始字节替换以下文件，原内容将丢失。\n\n"
                        +target+"\n\n请核对目标和来源。保存后不会自动打开文件。","确认覆盖");
            }
        };
    }

    void save(ResponseContent source, BooleanSupplier active, BooleanSupplier permitted, boolean uncertain) {
        if (source == null || source.partial() || prompting || !active.getAsBoolean() || page.busy()) return;
        Path path;
        prompting = true;
        try { path = dialogs.chooseFile(source.suggestedName()); }
        finally { prompting = false; }
        if (!active.getAsBoolean() || page.busy()) return;
        if (path == null) { cancelled(uncertain); return; }
        page.background("正在核对本地保存位置…",() -> {
            check(active,permitted);
            if (!path.isAbsolute() || path.getFileName() == null || path.toString().startsWith("\\\\")
                    || !path.equals(path.normalize())) throw new IllegalArgumentException("请选择本地普通文件");
            try { return SafeResultFilePublisher.capture(path); }
            catch (SafeResultFilePublisher.Failure failure) {
                throw new IllegalArgumentException("无法使用该保存位置，请选择本地普通文件，避开链接和目录。");
            }
        },target -> {
            if (!active.getAsBoolean()) return;
            if (target.existed()) {
                boolean replace;
                prompting = true;
                try { replace = dialogs.replace(target.path()); }
                finally { prompting = false; }
                if (!active.getAsBoolean() || page.busy()) return;
                if (!replace) { cancelled(uncertain); return; }
            }
            page.background("正在保存响应原始字节…",() -> {
                try {
                    check(active,permitted);
                    // Cleanup failures are surfaced here without writing local path names to logs.
                    return SafeResultFilePublisher.publishPrivateDocument(target,source.fileBytes(),
                            () -> check(active,permitted)).isEmpty();
                } catch (SafeResultFilePublisher.Failure failure) {
                    throw new IllegalArgumentException(switch (failure.stage()) {
                        case TARGET_CHANGED, TARGET_BUSY -> "文件已变化或正在使用，未覆盖。请重新选择保存位置。";
                        case CLEANUP -> "保存中止，临时文件可能未清理，请检查所选目录。";
                        default -> "未能保存，请检查磁盘和写入权限。可从本次响应重新另存。";
                    });
                }
            },clean -> {
                if (!clean) page.warning("响应已保存，临时文件可能未清理，请检查所选目录。");
                else if (active.getAsBoolean()) notice("已保存 "+source.length()+" 字节 · 未重发请求",uncertain);
            });
        });
    }

    private static void check(BooleanSupplier active, BooleanSupplier permitted) {
        if (Thread.currentThread().isInterrupted() || !active.getAsBoolean()) throw new CancellationException();
        if (!permitted.getAsBoolean()) throw new IllegalArgumentException("现场或许可已变化，已停止保存。");
    }

    private void cancelled(boolean uncertain) {
        notice("已取消保存，可再次另存本次响应",uncertain);
    }

    private void notice(String message, boolean uncertain) {
        if (uncertain) page.warning(message+"。服务端处理结果仍须核对，请勿直接重发。");
        else page.status(message);
    }
}
