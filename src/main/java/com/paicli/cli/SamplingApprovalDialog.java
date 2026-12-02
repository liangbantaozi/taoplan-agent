package com.paicli.cli;

import javax.swing.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/** 反向请求可能与 CLI 正在读取的命令重叠，单独的确认窗口不占用终端输入。 */
final class SamplingApprovalDialog {
    private SamplingApprovalDialog() {}

    static boolean confirm(String server, String fullContent, BooleanSupplier stillActive) {
        AtomicReference<JDialog> active = new AtomicReference<>();
        FutureTask<Boolean> decision = new FutureTask<>(() -> {
            JTextArea text = new JTextArea(fullContent, 20, 72);
            text.setEditable(false);
            text.setLineWrap(true);
            text.setWrapStyleWord(true);
            text.setCaretPosition(0);
            Object[] options = {"拒绝", "允许一次"};
            JOptionPane pane = new JOptionPane(new JScrollPane(text), JOptionPane.QUESTION_MESSAGE,
                    JOptionPane.DEFAULT_OPTION, null, options, options[0]);
            JDialog dialog = pane.createDialog("MCP sampling · " + server);
            active.set(dialog);
            try {
                dialog.setVisible(true);
                return options[1].equals(pane.getValue());
            } finally {
                dialog.dispose();
            }
        });
        SwingUtilities.invokeLater(decision);
        try {
            while (stillActive.getAsBoolean()) {
                try {
                    return decision.get(100, TimeUnit.MILLISECONDS);
                } catch (TimeoutException ignored) {
                    // Close the dialog if the parent tool call or Team run ends.
                }
            }
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException e) {
            return false;
        } finally {
            decision.cancel(false);
            SwingUtilities.invokeLater(() -> {
                JDialog dialog = active.get();
                if (dialog != null) dialog.dispose();
            });
        }
    }
}
