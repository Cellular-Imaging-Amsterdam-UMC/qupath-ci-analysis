# CI Analysis starter for measurements, text, a table, a plot and an overlay.

# Set an exact measurement column, or leave NULL to choose a numeric column.
SOURCE <- NULL  # Prefer detections, then annotations, then the first input.
MEASUREMENT <- NULL
MAX_OVERLAYS <- 25L

# Read the request and its measurement table. Keep the original column names and IDs.
request_path <- commandArgs(trailingOnly = TRUE)[1]
request <- jsonlite::fromJSON(request_path, simplifyVector = FALSE)
sources <- request$sources
source <- SOURCE
if (is.null(source)) {
  available <- names(sources)
  source <- c(intersect(c("detections", "annotations"), available), available)[1]
}
binding <- sources[[source]]
encoding <- sub("(?i)-sig$", "", binding$encoding, perl = TRUE)
rows <- readr::read_delim(
  file.path(dirname(request_path), binding$path),
  delim = binding$delimiter, locale = readr::locale(encoding = encoding),
  col_types = readr::cols(.default = readr::col_character()),
  name_repair = "minimal", show_col_types = FALSE
)

metadata <- c("Image", "Project Image", "Project Entry ID", "Object ID", "Object type",
              "Name", "Classification", "Parent", "ROI", "Z-slice", "Timepoint")
if (!is.null(MEASUREMENT) && !MEASUREMENT %in% names(rows)) {
  stop("Unknown measurement column: ", MEASUREMENT)
}
candidates <- setdiff(names(rows), metadata)
candidates <- candidates[order(startsWith(candidates, "Centroid"))]
if (!is.null(MEASUREMENT)) candidates <- MEASUREMENT
for (measurement in candidates) {
  values <- suppressWarnings(as.numeric(rows[[measurement]]))
  finite <- is.finite(values)
  if (any(finite)) break
}
if (!length(candidates) || !any(finite)) {
  stop("No finite numeric measurement found. Check Input Preview and set MEASUREMENT.")
}

# Print a summary for the Text tab and keep Object ID in the results table.
cat(sprintf("%s: %d rows; %d finite values for %s\n", source, nrow(rows), sum(finite), measurement))
output <- file.path(dirname(request_path), "output")
id_column <- "Object ID"
table_columns <- unique(c(intersect(id_column, names(rows)), measurement))
readr::write_csv(rows[finite, table_columns, drop = FALSE], file.path(output, "measurements.csv"))
table <- list(kind = "table", path = "measurements.csv", title = "Measurements")
if (source %in% c("annotations", "detections") && id_column %in% names(rows)) {
  table$source <- source
  table$object_id_column <- id_column
}

# Save a PNG preview and a matching SVG vector plot.
plot <- ggplot2::ggplot(data.frame(value = values[finite]), ggplot2::aes(x = value)) +
  ggplot2::geom_histogram(bins = 20, fill = "#237f6a") +
  ggplot2::labs(x = measurement, y = "Objects", title = "Measurement distribution") +
  ggplot2::theme_minimal()
ggplot2::ggsave(file.path(output, "distribution.png"), plot, device = ragg::agg_png,
                width = 7, height = 4, dpi = 180, bg = "white")
ggplot2::ggsave(file.path(output, "distribution.svg"), plot, device = svglite::svglite,
                width = 7, height = 4, bg = "white")
items <- list(table, list(kind = "plot", path = "distribution.png", svg = "distribution.svg",
                          title = "Measurement distribution"))

# Ask QuPath to render an image with outlines around the highest measurements.
if (!is.null(request[["image"]]) && !is.null(table[["source"]])) {
  ids <- rows[[id_column]][finite][order(values[finite], decreasing = TRUE)]
  ids <- head(ids[!is.na(ids) & nzchar(ids)], MAX_OVERLAYS)
  if (length(ids)) {
    overlays <- lapply(ids, function(id) {
      list(source = source, object_id = id, mode = "outline", color = "#41D69A")
    })
    items[[length(items) + 1L]] <- list(kind = "qupath_image", title = "Highest measurements",
                                        overlays = overlays)
  }
}

jsonlite::write_json(list(version = 1L, items = items),
                     file.path(output, "results.json"), auto_unbox = TRUE, pretty = TRUE)
