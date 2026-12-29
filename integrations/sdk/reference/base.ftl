<#-- Dokka's own page (base.ftl, Apache-2.0) without its search and highlighter, which so few classes do not need (D-0373).
     The docs put their look into the two files of Dokka's logo. -->
<!DOCTYPE html>
<html class="no-js" lang="en">
<head>
    <meta charset="UTF-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <title>${pageName} · OgCloud SDK</title>
    <script>
        // Light or dark as chosen in the docs. Dokka's button asks its own key and tells onDarkModeChanged.
        (() => {
            const page = document.documentElement;
            const show = (dark) => {
                page.dataset.theme = dark ? "dark" : "light";
                page.classList.toggle("theme-dark", dark);
            };
            const chosen = localStorage.getItem("theme");
            const dark = chosen === "dark" || (chosen !== "light" && matchMedia("(prefers-color-scheme: dark)").matches);
            show(dark);
            page.classList.replace("no-js", "js");
            localStorage.setItem("dokka-dark-mode", dark);
            window.onDarkModeChanged = (next) => {
                if (next === (page.dataset.theme === "dark")) return;
                show(next);
                localStorage.setItem("theme", page.dataset.theme);
            };
        })();
    </script>
    <style>
        .reference-links { display: flex; gap: 8px; align-items: center; margin-left: auto; }
        .reference-links a { color: inherit; text-decoration: none; }
    </style>
    <@template_cmd name="pathToRoot">
        <link rel="icon" href="${pathToRoot}images/logo-icon.svg">
        <#list ["styles/style.css", "ui-kit/ui-kit.min.css", "styles/logo-styles.css"] as sheet>
            <link rel="stylesheet" href="${pathToRoot}${sheet}">
        </#list>
        <script>var pathToRoot = "${pathToRoot}";</script>
        <script src="${pathToRoot}scripts/safe-local-storage_blocking.js"></script>
        <#list ["scripts/navigation-loader.js", "scripts/platform-content-handler.js", "ui-kit/ui-kit.min.js"] as script>
            <script src="${pathToRoot}${script}" defer></script>
        </#list>
    </@template_cmd>
</head>
<body>
<div class="root">
    <header class="navigation" id="navigation-wrapper">
        <@template_cmd name="pathToRoot">
            <a class="library-name--link" href="${pathToRoot}index.html">OgCloud SDK</a>
        </@template_cmd>
        <button class="navigation-controls--btn navigation-controls--btn_toc ui-kit_mobile-only" id="toc-toggle"
                type="button">Show or hide the contents</button>
        <div class="library-version" id="library-version"><@version/></div>
        <nav class="reference-links">
            <a href="https://docs.ogcloud.dev/plugins/set-up/">Docs</a>
            <button class="navigation-controls--btn navigation-controls--btn_theme" id="theme-toggle-button"
                    type="button">Switch between light and dark</button>
        </nav>
    </header>
    <div id="container">
        <nav id="leftColumn" class="sidebar" data-item-type="SECTION"
             data-item-config='{"defaultSize": 280, "minSize": 200, "maxSize": 400}'>
            <a class="toc--skip-link" href="#main">Skip to the page</a>
            <div class="dropdown" data-role="dropdown" id="toc-dropdown">
                <ul role="listbox" id="toc-listbox" class="dropdown--list dropdown--list_toc-list"
                    data-role="dropdown-listbox" aria-label="Contents">
                    <div class="dropdown--header">
                        <span>OgCloud SDK</span>
                        <button class="button" data-role="dropdown-toggle" aria-label="Close the contents">
                            <i class="ui-kit-icon ui-kit-icon_cross"></i>
                        </button>
                    </div>
                    <div class="sidebar--inner" id="sideMenu"></div>
                </ul>
                <div class="dropdown--overlay"></div>
            </div>
        </nav>
        <div id="resizer" class="resizer" data-item-type="BAR"></div>
        <div id="main" data-item-type="SECTION" role="main">
            <@content/>
            <div class="footer">
                <div class="footer--container">
                    Made with <a class="footer--link" href="https://github.com/Kotlin/dokka">Dokka</a>
                </div>
            </div>
        </div>
    </div>
</div>
</body>
</html>
