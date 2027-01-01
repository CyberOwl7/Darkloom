package app.darkloom.core

/** The filters that come with the app. An edit keeps the filter's settings, so changing one here is safe. */
object Filters {
    val all = listOf(
        NamedLook("Vivid", Look(contrast = 0.12f, vibrance = 0.5f, saturation = 0.08f, shadows = 0.1f)),
        NamedLook("Clean", Look(exposure = 0.15f, highlights = -0.3f, shadows = 0.35f, vibrance = 0.15f)),
        NamedLook("Golden", Look(temperature = 0.35f, tint = 0.05f, vibrance = 0.2f, highlights = -0.15f)),
        NamedLook("Frost", Look(temperature = -0.3f, exposure = 0.1f, saturation = -0.15f, contrast = 0.08f)),
        NamedLook(
            "Fade",
            Look(
                saturation = -0.2f,
                curves = Curves(all = Curve.of(0f to 0.1f, 0.25f to 0.28f, 0.75f to 0.76f, 1f to 0.94f)),
            ),
        ),
        NamedLook(
            "Film",
            Look(
                saturation = -0.1f,
                temperature = 0.1f,
                curves = Curves(
                    all = Curve.of(0f to 0.04f, 0.25f to 0.21f, 0.75f to 0.79f, 1f to 0.97f),
                    blue = Curve.of(0f to 0.06f, 0.5f to 0.5f, 1f to 0.93f),
                ),
            ),
        ),
        NamedLook(
            "Dusk",
            Look(
                exposure = -0.2f,
                contrast = 0.1f,
                curves = Curves(
                    red = Curve.of(0f to 0f, 0.3f to 0.27f, 0.75f to 0.8f, 1f to 1f),
                    blue = Curve.of(0f to 0.08f, 0.3f to 0.36f, 0.75f to 0.72f, 1f to 0.92f),
                ),
            ),
        ),
        NamedLook("Mono", Look(saturation = -1f, contrast = 0.1f)),
        NamedLook(
            "Noir",
            Look(
                saturation = -1f,
                contrast = 0.35f,
                curves = Curves(all = Curve.of(0f to 0f, 0.3f to 0.22f, 0.7f to 0.76f, 1f to 1f)),
            ),
        ),
        NamedLook(
            "Sepia",
            Look(
                saturation = -1f,
                curves = Curves(
                    red = Curve.of(0f to 0.05f, 0.5f to 0.57f, 1f to 1f),
                    green = Curve.of(0f to 0.03f, 0.5f to 0.5f, 1f to 0.95f),
                    blue = Curve.of(0f to 0.02f, 0.5f to 0.4f, 1f to 0.82f),
                ),
            ),
        ),
    )
}
