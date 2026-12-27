package datacube.pilot;

import javafx.application.Preloader;
import javafx.collections.ListChangeListener;
import javafx.stage.Stage;
import javafx.stage.Window;

/** Label only the disposable desktop, before the app applies OS title-bar theming. */
public final class PilotWindow extends Preloader implements ListChangeListener<Window> {
    @Override public void start(Stage unused) {
        Window.getWindows().addListener(this);
    }

    @Override public void onChanged(Change<? extends Window> change) {
        while (change.next()) for (Window w : change.getAddedSubList()) {
            if (w instanceof Stage app && "DataCube · 内网运维工作台".equals(app.getTitle())) {
                app.setTitle("DataCube · 本机演练 · 仅使用合成数据");
                Window.getWindows().removeListener(this);
                return;
            }
        }
    }
}
