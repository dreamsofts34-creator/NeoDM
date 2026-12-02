# Stock-UI drawables (reference only)

Two drawables from the cancelled spec 024 Fulguris default-UI port were
moved here (2026-12-02, spec 025 strip) because they break `:app`
resource linking and belong to UI that will never ship:

- `address_bar_background.xml` — references `@color/white`, which the
  app never defines (Fulguris defines it in its own res; the port copied
  the drawable but not the color).
- `popup_menu_background.xml` — references `?attr/colorSurface` /
  `?attr/colorSurfaceDim`, Material (Views) attributes the app does not
  have (no Material Views dependency).

Neither drawable is referenced by any layout or code (the stock UI was
never wired in). They are kept here as reference for the cancelled port,
outside the compiled `res/` tree.
