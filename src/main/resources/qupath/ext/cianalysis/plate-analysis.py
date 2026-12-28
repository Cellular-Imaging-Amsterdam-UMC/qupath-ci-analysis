# Plate Analysis. Associate independently measured objects with fields, then wells.
def well_key(value):
    m = re.fullmatch(r"([a-zA-Z]{1,2})0*([1-9]\d{0,2})", str(value).strip())
    if not m:
        raise ValueError(f"Invalid well '{value}'. Set HCS well metadata, for example B02.")
    return f"{m[1].upper()}{int(m[2]):02d}"


def reference_set(value):
    return {well_key(w) for w in re.split(r"[\s,;]+", value) if w}


def robust_outliers(values):
    centre = values.median()
    spread = 1.4826 * (values - centre).abs().median()
    if not np.isfinite(spread) or spread == 0:
        return pd.Series(np.nan, index=values.index)
    return ((values - centre).abs() > 3 * spread).astype(float).where(values.notna())


def coordinates(well):
    letters, number = re.fullmatch(r"([A-Z]+)(\d+)", well).groups()
    row = 0
    for letter in letters:
        row = 26 * row + ord(letter) - 64
    return row, letters, int(number)


def heatmap(ax, wells, metric, title, cmap, digits=1):
    points = [coordinates(w) for w in wells.index]
    rows = sorted({(r, name) for r, name, _ in points})
    cols = sorted({c for _, _, c in points})
    grid = np.full((len(rows), len(cols)), np.nan)
    ri = {r: i for i, (r, _) in enumerate(rows)}
    ci = {c: i for i, c in enumerate(cols)}
    for (r, _, c), v in zip(points, wells[metric]):
        grid[ri[r], ci[c]] = v
    from textwrap import fill
    ax.set_title(fill(title, width=33), fontsize=11, pad=10)
    if not np.isfinite(grid).any():
        ax.text(.5, .5, "Insufficient data", ha="center", va="center", transform=ax.transAxes)
        ax.axis("off")
        return
    image = ax.imshow(grid, cmap=cmap, aspect="auto")
    ax.set_xticks(np.arange(len(cols)), [f"{c:02d}" for c in cols],
                  fontsize=max(5, min(10, 170 / len(cols))))
    ax.xaxis.tick_top()
    ax.set_yticks(np.arange(len(rows)), [s for _, s in rows], fontsize=9)
    ax.tick_params(which="both", length=0)
    for spine in ax.spines.values():
        spine.set_visible(False)
    ax.set_xticks(np.arange(len(cols) + 1) - .5, minor=True)
    ax.set_yticks(np.arange(len(rows) + 1) - .5, minor=True)
    ax.grid(which="minor", color="white", linewidth=1)
    if len(cols) <= 8 and len(rows) <= 16:
        for i, j in np.ndindex(grid.shape):
            v = grid[i, j]
            if np.isfinite(v):
                lum = np.dot(image.cmap(image.norm(v))[:3], [.3, .59, .11])
                ax.text(j, i, f"{v:,.{digits}f}", ha="center", va="center",
                        fontsize=9 if len(cols) < 6 else 7,
                        color=INK if lum > .58 else "white", weight="bold")
    else:
        ax.figure.colorbar(image, ax=ax, shrink=.75)


def summarize_plate(data, options):
    """One plate including all wells, even if a field has no measurable objects."""
    data = data.copy()
    data["Well"] = data.Well.map(well_key)
    stat = options.get("statistic", "POSITIVE")
    threshold = options.get("threshold", .5)
    marker = options.get("marker", "")
    area = options.get("area", "")
    metric = {"POSITIVE": "Positive %", "COUNT": "Measured", "MEAN": "Mean",
              "MEDIAN": "Median"}[stat]
    numbers(data, ["Object", "Value", "Marker", "Area", "Assigned", "Nuclear marker", "Cytoplasmic marker"])
    data["Eligible"] = data.Object.eq(1)
    if stat == "COUNT":
        data["Value"] = data.Eligible.astype(float).where(data.Eligible)
    elif not data.Value.notna().any():
        raise ValueError("No finite values for " + options.get("measurement", "the chosen measurement"))
    data["Valid"] = data.Eligible & data.Value.notna()
    data.loc[~data.Valid, "Value"] = np.nan
    data["Positive"] = (data.Value >= threshold).astype(float).where(data.Valid)
    for column in ("Marker", "Area", "Assigned", "Nuclear marker", "Cytoplasmic marker"):
        data.loc[~data.Valid, column] = np.nan
    for key, name in (("marker", "Marker"), ("area", "Area"), ("countMeasurement", "Assigned")):
        if options.get(key) and data.Valid.any() and not data[name].notna().any():
            raise ValueError(f"Missing measured values for {key} '{options[key]}'.")
    data["Outlier"] = data.groupby("Well").Area.transform(robust_outliers) if area else np.nan

    def summary(by):
        groups = data.groupby(by, sort=True)
        s = groups.agg(Objects=("Eligible", "sum"), Measured=("Valid", "sum"),
                       Mean=("Value", "mean"), Median=("Value", "median"))
        if stat == "COUNT":
            s.drop(columns=["Mean", "Median"], inplace=True)
        else:
            s["Positive"] = groups.Positive.sum(min_count=1)
            s["Positive %"] = 100 * groups.Positive.mean()
        if options.get("countMeasurement"):
            s["Assigned"] = groups.Assigned.sum(min_count=1)
            s["Assigned per object"] = groups.Assigned.mean()
        if marker:
            for column in ("Marker", "Nuclear marker", "Cytoplasmic marker"):
                if data[column].notna().any():
                    s["Median " + column.lower()] = groups[column].median()
        if area:
            s["Median area"] = groups.Area.median()
            s["Area outliers %"] = 100 * groups.Outlier.mean()
        s["Field count"] = groups.Field.nunique()
        return s

    fields = summary(["Well", "Field"]).drop(columns="Field count").reset_index()
    source_cols = [c for c in ("Image", "Project Entry ID") if c in data]
    if source_cols:
        fields = fields.merge(data[["Well", "Field"] + source_cols].drop_duplicates(),
                              how="left", on=["Well", "Field"], validate="one_to_one")
    wells = summary("Well")
    wells["Response"] = wells[metric]
    fields["Response"] = fields[metric]
    treatments = data.groupby("Well").Treatment.agg(lambda x: ", ".join(sorted(set(x.dropna().astype(str)) - {""})))
    wells["Treatment"] = treatments
    refs = reference_set(options.get("controls", ""))
    high = reference_set(options.get("positiveControls", ""))
    if refs & high:
        raise ValueError("A well cannot be both a reference and a positive control.")
    missing = (refs | high) - set(wells.index)
    if missing:
        raise ValueError("Control wells absent from the selection: " + ", ".join(sorted(missing)))
    wells["Role"] = np.select([wells.index.isin(refs), wells.index.isin(high)],
                              ["Reference", "Positive control"], default="Sample")
    controls = wells[wells.Role == "Reference"]
    positives = wells[wells.Role == "Positive control"]
    robust = options.get("normalization", "STANDARD") == "ROBUST"

    def zscores(values):
        reference = values.loc[controls.index].dropna()
        if len(reference) < 2:
            return np.nan
        centre = reference.median() if robust else reference.mean()
        spread = 1.4826 * (reference - centre).abs().median() if robust else reference.std(ddof=1)
        return (values - centre) / spread if spread > 0 else np.nan

    def zprime(a, b):
        a, b = a.dropna(), b.dropna()
        if len(a) < 2 or len(b) < 2:
            return np.nan
        gap = abs(a.mean() - b.mean())
        return 1 - 3 * (a.std(ddof=1) + b.std(ddof=1)) / gap if gap else np.nan

    wells["Response Z"] = zscores(wells.Response)
    wells["Count Z"] = zscores(wells.Measured)
    if marker:
        wells["Marker Z"] = zscores(wells["Median marker"])
    wells["Reference delta"] = wells.Response - controls.Response.median() if controls.Response.notna().any() else np.nan
    prime = zprime(controls.Response, positives.Response)
    gap = positives.Response.mean() - controls.Response.mean()
    wells["Control range %"] = (100 * (wells.Response - controls.Response.mean()) / gap
                                 if np.isfinite(gap) and gap != 0 else np.nan)
    wells["Area flag"] = (wells["Area outliers %"] > options.get("maxAreaOutliers", 20)) if area else False
    wells["Count flag"] = ((wells["Count Z"] < options.get("minCountZ", -3)) |
                             (wells.Measured < options.get("minimum", 1)))
    wells["No data"] = wells.Response.isna()
    cutoff = options.get("scoreThreshold", 3)
    score = wells["Response Z"]
    hit = score <= -cutoff if options.get("direction") == "LOW" else score >= cutoff
    wells["Review"] = wells.Role.eq("Sample") & hit & ~wells["Area flag"] & ~wells["Count flag"] & ~wells["No data"]
    wells["QC"] = [" · ".join([reason for reason, active in zip(
        ["No data", "Low count", "Area outliers"], row) if active]) or "Pass"
        for row in wells[["No data", "Count flag", "Area flag"]].itertuples(index=False, name=None)]
    marker_groups = bins = None
    if marker and stat != "COUNT":
        valid = data[data.Valid & data.Marker.notna()].copy()
        marker_groups = valid.groupby(["Well", "Positive"]).Marker.agg(["count", "mean", "median"]).reset_index()
        for n, label in ((0, "negative"), (1, "positive")):
            wells["Median marker · " + label] = marker_groups.loc[marker_groups.Positive == n].set_index("Well")["median"]
        valid["Quartile"] = valid.groupby("Well").Marker.transform(
            lambda v: pd.qcut(v, 4, labels=False, duplicates="drop") + 1)
        grouped = valid.groupby(["Well", "Quartile"])
        bins = grouped.Positive.agg(["size", "sum", "mean"]).rename(
            columns={"size": "Measured", "sum": "Positive", "mean": "Positive %"}).reset_index()
        bins["Positive %"] *= 100
        bins["Median marker"] = grouped.Marker.median().to_numpy()
    quality = pd.DataFrame([{"Fields": len(fields), "Wells": len(wells), "Measured": int(wells.Measured.sum()),
                             "Response metric": metric, "Measurement": options.get("measurement", ""),
                             "Positive threshold": threshold if stat != "COUNT" else "",
                             "Control wells": controls.Response.count(), "Positive control wells": positives.Response.count(),
                             "Reference mean": controls.Response.mean(), "Positive control mean": positives.Response.mean(),
                             "Normalization": "Median / scaled MAD" if robust else "Mean / sample SD",
                             "Reference median": controls.Response.median() if len(controls) else np.nan,
                             "Reference SD": controls.Response.std(ddof=1), "Z prime": prime,
                             "Flagged wells": (wells.QC != "Pass").sum(), "Review candidates": wells.Review.sum()}])
    return wells, fields, quality, marker_groups, bins


def plot_plate(report, plate, result, prefix, index):
    wells, fields, quality, statuses, bins = result
    options = report.opts
    feature = options.get("measurement", "Objects")
    response = quality.loc[0, "Response metric"]
    title = options.get("title", "Plate Analysis")
    marker = options.get("marker", "")
    main = f"{response} · {feature}" if response != "Measured" else "Object count"
    if response == "Positive %":
        main = f"{feature} ≥ {options.get('threshold', .5):g} (%)"
    maps = [("Response", main, "viridis", 0 if response == "Measured" else 2)]
    if marker:
        maps.append(("Median marker", f"Median · {marker}", "magma", 1))
    if response != "Measured":
        maps.append(("Measured", "Measured objects", "cividis", 0))
    maps_qc = []
    if wells["Response Z"].notna().any():
        maps_qc.append(("Response Z", "Response Z", "plasma", 2))
    if wells["Count Z"].notna().any() and response != "Measured":
        maps_qc.append(("Count Z", "Count Z", "viridis", 2))
    if options.get("area"):
        maps_qc.append(("Area outliers %", "Area outliers (%)", "inferno", 1))
    for k, label, charts in [("overview", "Well response", maps), ("qc", "Quality and reference scores", maps_qc)]:
        if not charts:
            continue
        fig, axes = plt.subplots(1, len(charts), figsize=(max(6, len(charts) * 4.3), 5.8), layout="constrained")
        for ax, args in zip(np.atleast_1d(axes), charts):
            heatmap(ax, wells, *args)
        heading = title if title == plate else f"{title}  /  {plate}"
        fig.suptitle(heading[:90], fontsize=14, fontweight="bold")
        report.plot(fig, prefix + k, f"{plate} · {label}")
    if index < 8 and bins is not None and not bins.empty:
        fig, pair = plt.subplots(1, 2, figsize=(11, 5), layout="constrained")
        for role, color in zip(("Sample", "Reference", "Positive control"), PALETTE):
            frame = wells[wells.Role == role]
            if frame.empty:
                continue
            pair[0].scatter(frame["Median marker"], frame["Positive %"], s=42, color=color, label=role)
            if len(wells) <= 35:
                for well, row in frame.iterrows():
                    pair[0].annotate(well, (row["Median marker"], row["Positive %"]),
                                     xytext=(3, 3), textcoords="offset points", fontsize=8)
            curves = bins[bins.Well.isin(frame.index)]
            if len(frame) <= 60:
                for _, points in curves.groupby("Well"):
                    pair[1].plot(points.Quartile, points["Positive %"], color=color, alpha=.34, lw=1)
            med = curves.groupby("Quartile")["Positive %"].median().reindex([1, 2, 3, 4])
            pair[1].plot(med.index, med.values, color=color, lw=2.4, marker="o", label=role)
        pair[0].set(xlabel=marker, ylabel="Positive (%)", title="Between wells")
        pair[1].set(xticks=[1, 2, 3, 4], xlabel="Marker quartile within a well", ylabel="Positive (%)",
                    title="Within wells · bold line shows median")
        for ax in pair:
            ax.legend(frameon=False, fontsize=8)
            ax.grid(alpha=.14)
        report.plot(fig, prefix + "marker", f"{plate} · Marker and positivity")
    if len(wells) <= 72:
        fig, ax = plt.subplots(figsize=(max(8, min(16, len(wells) * .52)), 4.9), layout="constrained")
        groups = dict(tuple(fields.groupby("Well")))
        for i, (well, row) in enumerate(wells.iterrows()):
            y = groups[well].Response.values
            color = ORANGE if row.Role == "Reference" else BLUE if row.Role == "Positive control" else TEAL
            ax.scatter(i + (np.linspace(-.20, .20, len(y)) if len(y) > 1 else np.zeros(len(y))), y,
                       s=13, color=color, alpha=.66)
            ax.hlines(row.Response, i - .35, i + .35, color=INK, lw=2.2)
        ax.set_xticks(np.arange(len(wells)), wells.index, rotation=65)
        ax.set(ylabel=response, title="Field variability  /  horizontal line shows the well summary")
        report.plot(fig, prefix + "fields", f"{plate} · Field variation")


def run_plate(report):
    frame = report.data("objects")
    if frame.empty:
        raise ValueError("Select fields containing measurements.")
    parts = [[] for _ in range(5)]
    for i, (plate, data) in enumerate(frame.groupby("Plate", sort=False)):
        try:
            result = summarize_plate(data, report.opts)
        except ValueError as exc:
            raise ValueError(f"{plate}: {exc}") from exc
        w, fields, quality, statuses, bins = result
        print(f"{plate} · {len(w)} wells · {len(fields)} fields · {int(w.Measured.sum())} measured objects")
        print(f"QC flags: {(w.QC != 'Pass').sum()} · Review candidates: {w.Review.sum()}")
        if w["Response Z"].isna().all():
            print("Response Z unavailable. Select two or more measurable reference wells with nonzero spread.")
        if np.isfinite(quality.loc[0, "Z prime"]):
            print(f"Z prime: {quality.loc[0, 'Z prime']:.3f}. Uses control means and sample SDs.")
        else:
            print("Z prime unavailable. It requires two distinct control means and at least two wells in each group.")
        if i < 12:
            plot_plate(report, plate, result, f"p{i+1:02}-", i)
        for out, table in zip(parts, [w.reset_index(), fields, quality, statuses, bins]):
            if table is not None:
                table.insert(0, "Plate", plate)
                out.append(table)
    if len(parts[0]) > 12:
        print("Plots show the first 12 plates. Tables include all plates.")
    for subset, (key, title) in zip(parts, [
            ("wells", "Well summaries"), ("fields-data", "Field summaries"), ("plate-qc", "Plate QC"),
            ("marker-status", "Marker by positive status"), ("marker-quartiles", "Within-well quartiles")]):
        if subset:
            report.table(collect(subset), key, title)
    print("Well responses pool measured objects across fields. Positive means at or above the threshold.")
    print("Scores use reference wells per plate. Small control groups and low spread can inflate Z scores.")
    print("A review candidate must pass the count and area filters. All measurements remain in the tables.")
    print("Area outliers are outside the well median ± 3 × 1.4826 MAD. No score is assigned at zero MAD.")
    print("Cells and fields within a well do not constitute independent biological replicates.")


if __name__ == "__main__":
    report = Report(Path(sys.argv[1]))
    run_plate(report)
    report.finish()
