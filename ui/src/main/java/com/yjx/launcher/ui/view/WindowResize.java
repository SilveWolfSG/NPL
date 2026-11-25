package com.yjx.launcher.ui.view;

import javafx.scene.Cursor;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Region;
import javafx.stage.Stage;

/**
 * 无边框窗口的缩放：在窗口最外圈 margin 像素内按住拖动改 stage 尺寸。
 *
 * <p>{@code StageStyle.TRANSPARENT} 之后系统自带的边缘缩放失效，所以自己在场景根的
 * 外边距区域（就是画阴影的那圈留白）上挂鼠标事件：靠近哪条边就改哪条边，
 * 左上角等位置按两个方向同时改；同时按当前边设置对应光标。</p>
 */
public final class WindowResize {

    private static final double MIN_WIDTH = 1000;
    private static final double MIN_HEIGHT = 660;

    private static final int NORTH = 1;
    private static final int SOUTH = 2;
    private static final int WEST = 4;
    private static final int EAST = 8;

    private WindowResize() {
    }

    public static void install(Stage stage, Region root, double margin) {
        double[] start = new double[6];
        int[] edge = {0};

        root.setOnMouseMoved(e -> root.setCursor(cursorFor(edgeAt(root, e.getX(), e.getY(), margin), stage)));

        root.setOnMousePressed(e -> {
            edge[0] = 0;
            if (e.getButton() != MouseButton.PRIMARY || stage.isMaximized()) {
                return;
            }
            int current = edgeAt(root, e.getX(), e.getY(), margin);
            if (current == 0) {
                return;
            }
            edge[0] = current;
            start[0] = e.getScreenX();
            start[1] = e.getScreenY();
            start[2] = stage.getX();
            start[3] = stage.getY();
            start[4] = stage.getWidth();
            start[5] = stage.getHeight();
            e.consume();
        });

        root.setOnMouseDragged(e -> {
            if (edge[0] == 0) {
                return;
            }
            double dx = e.getScreenX() - start[0];
            double dy = e.getScreenY() - start[1];

            double x = start[2];
            double y = start[3];
            double width = start[4];
            double height = start[5];

            if ((edge[0] & WEST) != 0) {
                width = start[4] - dx;
                x = start[2] + dx;
                if (width < MIN_WIDTH) {
                    width = MIN_WIDTH;
                    x = start[2] + (start[4] - MIN_WIDTH);
                }
            } else if ((edge[0] & EAST) != 0) {
                width = Math.max(MIN_WIDTH, start[4] + dx);
            }

            if ((edge[0] & NORTH) != 0) {
                height = start[5] - dy;
                y = start[3] + dy;
                if (height < MIN_HEIGHT) {
                    height = MIN_HEIGHT;
                    y = start[3] + (start[5] - MIN_HEIGHT);
                }
            } else if ((edge[0] & SOUTH) != 0) {
                height = Math.max(MIN_HEIGHT, start[5] + dy);
            }

            stage.setX(x);
            stage.setY(y);
            stage.setWidth(width);
            stage.setHeight(height);
            e.consume();
        });

        root.setOnMouseReleased(e -> edge[0] = 0);
    }

    private static int edgeAt(Region root, double x, double y, double margin) {
        if (root.getScene() == null) {
            return 0;
        }
        double width = root.getWidth();
        double height = root.getHeight();
        int result = 0;
        if (y <= margin) {
            result |= NORTH;
        } else if (y >= height - margin) {
            result |= SOUTH;
        }
        if (x <= margin) {
            result |= WEST;
        } else if (x >= width - margin) {
            result |= EAST;
        }
        return result;
    }

    private static Cursor cursorFor(int edge, Stage stage) {
        if (edge == 0) {
            return Cursor.DEFAULT;
        }
        boolean west = (edge & WEST) != 0;
        boolean east = (edge & EAST) != 0;
        boolean north = (edge & NORTH) != 0;
        boolean south = (edge & SOUTH) != 0;
        if ((north && west) || (south && east)) {
            return Cursor.NW_RESIZE;
        }
        if ((north && east) || (south && west)) {
            return Cursor.NE_RESIZE;
        }
        if (north) {
            return Cursor.N_RESIZE;
        }
        if (south) {
            return Cursor.S_RESIZE;
        }
        if (west) {
            return Cursor.W_RESIZE;
        }
        return Cursor.E_RESIZE;
    }
}
