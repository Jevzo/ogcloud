use tauri::{
    AppHandle, Manager, Runtime, WebviewUrl, WebviewWindowBuilder, webview::PageLoadEvent,
};
use tauri_plugin_log::log;

const NETWORKS: &str = "networks";
const NETWORKS_SIZE: (f64, f64) = (720.0, 560.0);
const NETWORKS_SMALLEST: (f64, f64) = (560.0, 420.0);

/// Brings the window with the list of networks to the front, opening it first if there is none.
pub fn show_networks<R: Runtime>(app: &AppHandle<R>) -> tauri::Result<()> {
    if let Some(window) = app.get_webview_window(NETWORKS) {
        window.unminimize()?;
        window.show()?;
        return window.set_focus();
    }
    WebviewWindowBuilder::new(app, NETWORKS, WebviewUrl::default())
        .title("OgCloud")
        .inner_size(NETWORKS_SIZE.0, NETWORKS_SIZE.1)
        .min_inner_size(NETWORKS_SMALLEST.0, NETWORKS_SMALLEST.1)
        .on_page_load(|window, load| {
            if load.event() == PageLoadEvent::Finished {
                log::info!("The {} window shows {}", window.label(), load.url());
            }
        })
        .build()?;
    Ok(())
}
