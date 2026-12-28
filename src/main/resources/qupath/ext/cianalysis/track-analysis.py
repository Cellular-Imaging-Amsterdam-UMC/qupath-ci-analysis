# Summarize each source movie separately. Track IDs are local to the movie.
from matplotlib.collections import LineCollection


def circle_mean(series):
    a = series.dropna().to_numpy()
    if not len(a):
        return np.nan
    vector = np.mean(np.exp(1j * np.deg2rad(a)))
    return np.angle(vector, deg=True) if abs(vector) > 1e-8 else np.nan


def correlate(a, b):
    valid = a.notna() & b.notna()
    a, b = a[valid], b[valid]
    if len(a) < 2 or a.nunique() < 2 or b.nunique() < 2:
        return np.nan
    return a.corr(b)


def track_quality(all_rows, frame_count, pixel):
    # Same review criteria as the current CI Trackastra extension for older archives.
    rates = all_rows["Speed um per frame"].dropna()
    median = rates.median() if len(rates) else 0
    mad = (rates - median).abs().median() if len(rates) else 0
    threshold = max(2 * pixel, 3 * median, median + 5 * 1.4826 * mad)
    groups = all_rows.groupby("Track ID")
    last = groups.tail(1)
    events = []
    for label, rows in (
        ("Gap", all_rows[groups.Frame.diff() > 1]),
        ("Large jump", all_rows[all_rows["Speed um per frame"] > threshold]),
        ("Short track", last[last["Track ID"].isin(groups.size().loc[lambda s: s <= 3].index)]),
        ("Early end", last[(last.Frame < frame_count) & ~last["Track ID"].isin(all_rows["Parent ID"])]),
    ):
        f = rows[["Track ID", "Frame", "X um", "Y um", "Speed um per frame"]].copy()
        f["Jump threshold um per frame"] = threshold
        f["Review"] = label
        events.append(f)
    return collect(events).sort_values(["Frame", "Track ID"])


def motion(tracks, counts, options, *, pixel=0, shape=None, coverage=None, events=None):
    tracks = tracks.copy()
    counts = counts.copy()
    numbers(tracks, ["Track ID", "Parent ID", "Frame", "Time s", "X um", "Y um",
                     "Speed um per min", "Speed um per frame", "Direction deg"])
    numbers(counts, ["Frame", "Time s", "Objects"])
    if tracks.empty or counts.empty:
        raise ValueError("No tracked objects in this series.")
    if (tracks[["Track ID", "Parent ID", "Frame", "X um", "Y um"]].isna().any().any()
            or (tracks["Track ID"] <= 0).any() or (tracks["Parent ID"] < 0).any()
            or (tracks[["Track ID", "Parent ID", "Frame"]] % 1 != 0).any().any()
            or tracks.duplicated(["Track ID", "Frame"]).any()):
        raise ValueError("Expected one position per track and frame with valid Trackastra IDs.")
    tracks.sort_values(["Track ID", "Frame"], inplace=True)
    counts.sort_values("Frame", inplace=True)
    if not np.array_equal(counts.Frame.to_numpy(), np.arange(1, len(counts) + 1)):
        raise ValueError("Frame counts must include each frame exactly once, starting at frame 1.")
    counts.set_index("Frame", inplace=True)
    observed = tracks.groupby("Frame").size().reindex(counts.index, fill_value=0)
    if not np.array_equal(counts.Objects.to_numpy(), observed.to_numpy()) or observed.sum() != len(tracks):
        raise ValueError("Track rows do not match per-frame object counts.")
    calibrated = counts["Time s"].notna().all()
    if calibrated and (counts["Time s"].diff().dropna() <= 0).any():
        raise ValueError("Elapsed seconds must increase between frames.")
    if not calibrated and counts["Time s"].notna().any():
        raise ValueError("Time calibration is incomplete.")
    if calibrated and not np.allclose(tracks["Time s"], tracks.Frame.map(counts["Time s"])):
        raise ValueError("Per-track timestamps disagree with the frame table.")
    if events is None:
        events = track_quality(tracks, len(counts), pixel)
    else:
        events = events.copy()
        numbers(events, ["Track ID", "Frame", "X um", "Y um"])
    all_counts = tracks.groupby("Track ID").size()
    if tracks.groupby("Track ID")["Parent ID"].nunique().gt(1).any():
        raise ValueError("A track has inconsistent parent IDs.")
    retained = all_counts[all_counts >= options.get("minFrames", 1)].index
    if not len(retained):
        raise ValueError("No tracks meet the minimum length. Reduce Minimum observations.")
    tracks = tracks[tracks["Track ID"].isin(retained)].copy()
    counts["Retained objects"] = tracks.groupby("Frame").size().reindex(counts.index, fill_value=0)
    speed = "Speed um per min" if calibrated else "Speed um per frame"
    speed_label = "Speed (µm/min)" if calibrated else "Speed (µm/frame)"
    if calibrated:
        factor = 3600 if counts["Time s"].max() >= 7200 else 60
        axis = "Elapsed time (hours)" if factor == 3600 else "Elapsed time (minutes)"
        counts[axis] = counts["Time s"] / factor
        tracks[axis] = tracks["Time s"] / factor
    else:
        axis = "Frame"
    groups = tracks.groupby("Track ID")
    dx, dy = groups["X um"].diff(), -groups["Y um"].diff()
    gap = groups.Frame.diff()
    tracks["Segment"] = (gap > 1).groupby(tracks["Track ID"]).cumsum()
    # Report endpoint displacements across skipped frames, and break plotted trajectories at gaps.
    tracks["Step um"] = np.hypot(dx, dy)
    tracks["Direction deg"] = np.rad2deg(np.arctan2(dy, dx)).where(tracks["Step um"] > 0)
    tracks["Speed um per frame"] = tracks["Step um"] / gap
    tracks["Speed um per min"] = tracks["Step um"] * 60 / groups["Time s"].diff() if calibrated else np.nan
    by_frame = tracks.groupby("Frame")
    counts["Median speed"] = by_frame[speed].median()
    counts["Linked"] = by_frame[speed].count().reindex(counts.index, fill_value=0)
    counts["Mean direction deg"] = by_frame["Direction deg"].agg(circle_mean)
    counts["Gap arrivals"] = tracks.loc[gap > 1].groupby("Frame").size().reindex(counts.index, fill_value=0)
    summary = groups.agg(parent=("Parent ID", "first"), first=("Frame", "min"), last=("Frame", "max"),
                         frames=("Frame", "size"), path_um=("Step um", "sum"),
                         direction_deg=("Direction deg", circle_mean), gaps=("Segment", "max"))
    summary[speed] = groups[speed].median()
    net_x = groups["X um"].last() - groups["X um"].first()
    net_y = groups["Y um"].first() - groups["Y um"].last()
    summary["Net displacement um"] = np.hypot(net_x, net_y)
    summary["Net direction deg"] = np.degrees(np.arctan2(net_y, net_x)).where(summary["Net displacement um"] > 0)
    summary["Straightness"] = summary["Net displacement um"] / summary.path_um.replace(0, np.nan)
    summary["Duration frames"] = summary["last"] - summary["first"]
    if calibrated:
        summary["Duration min"] = (groups["Time s"].last() - groups["Time s"].first()) / 60
        summary["Mean speed um per min"] = summary.path_um / summary["Duration min"].replace(0, np.nan)
    else:
        summary["Mean speed um per frame"] = summary.path_um / summary["Duration frames"].replace(0, np.nan)
    children = tracks[tracks["Parent ID"] > 0].drop_duplicates("Track ID")
    summary["Retained children"] = children.groupby("Parent ID").size().reindex(summary.index, fill_value=0)
    counts["Division parents"] = children.groupby("Parent ID").Frame.min().value_counts().reindex(counts.index, fill_value=0)
    events["Retained"] = events["Track ID"].isin(summary.index)
    events = events.merge(counts[["Time s"]], left_on="Frame", right_index=True, how="left")
    summary["Review events"] = events.groupby("Track ID").size().reindex(summary.index, fill_value=0)
    feature_columns = []
    if shape is not None:
        identifiers = ["Track ID", "Frame"]
        feature_columns = [c for c in shape if c not in identifiers + ["Image", "Project Entry ID"] and c not in tracks]
        if not feature_columns:
            raise ValueError("No shape or signal measurements were found in the linked image.")
        numbers(shape, identifiers + feature_columns)
        shape = shape.dropna(subset=identifiers)
        if shape.duplicated(identifiers).any():
            raise ValueError("The measurements contain two objects with the same track and frame. Use a single tracking input.")
        if {"Min diameter µm", "Max diameter µm"}.issubset(shape):
            shape = shape.copy()
            shape["Aspect ratio"] = shape["Max diameter µm"] / shape["Min diameter µm"].replace(0, np.nan)
            feature_columns.append("Aspect ratio")
        tracks = tracks.merge(shape[identifiers + feature_columns], on=identifiers, how="left",
                              validate="one_to_one", indicator=True)
        if (tracks["_merge"] != "both").any():
            raise ValueError("The track IDs and frames do not match the connected measurements. Check the image and run.")
        tracks.drop(columns=["_merge"], inplace=True)
        counts = counts.join(tracks.groupby("Frame")[feature_columns].median())
        summary = summary.join(tracks.groupby("Track ID")[feature_columns].median().add_prefix("Median "))
    association = None
    if coverage is not None:
        area = coverage[["t", "confluence_pct"]].copy()
        numbers(area, ["t", "confluence_pct"])
        if area.t.duplicated().any() or not counts.index.isin(area.t).all():
            raise ValueError("Confluence must supply one result for every frame of this image.")
        counts = counts.join(area.set_index("t"))
        x, y = counts.Objects, counts.confluence_pct
        association = pd.DataFrame([{"Frames": (x.notna() & y.notna()).sum(), "Pearson r": correlate(x, y),
                                     "Spearman rho": correlate(x.rank(), y.rank()),
                                     "Pearson first differences": correlate(x.diff(), y.diff())}])
    return dict(observations=tracks, tracks=summary.reset_index(), counts=counts.reset_index(),
                quality=events, association=association, axis=axis, speed=speed, speed_label=speed_label,
                features=feature_columns)


def plot_motion(report, r, title, prefix):
    obs, summary, counts = r["observations"], r["tracks"], r["counts"]
    axis, speed, speed_label = r["axis"], r["speed"], r["speed_label"]

    def series(ax, col, ylabel, color):
        ax.plot(counts[axis], counts[col], color=color, lw=1.6, marker="o" if len(counts) < 30 else None)
        ax.set_ylabel(ylabel)
        ax.grid(axis="y", alpha=.18)
        ax.margins(x=.025)
        ax.set_ylim(bottom=0)

    n = 3 if r["association"] is not None else 2
    fig, panels = plt.subplots(n, 1, sharex=True, figsize=(9, 2.45 * n + 1), layout="constrained")
    series(panels[0], "Objects", "All objects", TEAL)
    if not counts.Objects.equals(counts["Retained objects"]):
        panels[0].plot(counts[axis], counts["Retained objects"], color=PLUM, lw=1.5, label="Retained")
        panels[0].legend(frameon=False)
    if n == 3:
        series(panels[1], "confluence_pct", "Coverage (%)", BLUE)
    series(panels[-1], "Median speed", speed_label, ORANGE)
    panels[0].set_title(title + "  /  Counts and movement")
    panels[-1].set_xlabel(axis)
    report.plot(fig, prefix + "-timeline", title + " · Time series")
    if n == 3:
        fig, ax = plt.subplots(figsize=(8, 5), layout="constrained")
        im = ax.scatter(counts.Objects, counts.confluence_pct, c=counts[axis], cmap="viridis", s=27, alpha=.86)
        fig.colorbar(im, ax=ax, label=axis)
        ax.set(xlabel="All detected objects", ylabel="Coverage (%)")
        values = r["association"].iloc[0, 1:]
        labels = ["Pearson r", "Spearman ρ", "Δr"]
        ax.set_title("    ·    ".join(f"{key} {val:.3f}" if np.isfinite(val) else f"{key} n/a"
                                    for key, val in zip(labels, values)))
        report.plot(fig, prefix + "-association", title + " · Count and confluence")
    fig = plt.figure(figsize=(10, 4.8), layout="constrained")
    ax = fig.add_subplot(121)
    segments = [g[["X um", "Y um"]].values for _, g in obs.groupby(["Track ID", "Segment"]) if len(g) > 1]
    if segments:
        ax.add_collection(LineCollection(segments, colors=PALETTE, lw=1, alpha=.64))
        ax.autoscale()
    else:
        ax.scatter(obs["X um"], obs["Y um"], s=10, color=TEAL)
    ax.invert_yaxis()
    ax.set_aspect("equal", adjustable="datalim")
    ax.set(xlabel="X (µm)", ylabel="Y (µm)", title="Trajectories · breaks mark gaps")
    polar = fig.add_subplot(122, projection="polar")
    polar.hist(np.radians(obs["Direction deg"].dropna()), bins=np.linspace(-np.pi, np.pi, 17),
               color=TEAL, edgecolor="white")
    polar.set_title("Step direction · 0° right")
    report.plot(fig, prefix + "-tracks", title + " · Tracks and direction")
    if r["features"]:
        focus = summary.nlargest(report.opts.get("focus", 5), "frames")["Track ID"].tolist()
        visible = obs.loc[obs["Track ID"].isin(focus)]
        signals = [k for k in r["features"] if visible[k].notna().any()]
        if not signals:
            return
        y = report.opts.get("signal", "")
        signals = list(dict.fromkeys([s for s in (y, "Area µm^2", "Circularity") if s in signals] + signals))
        cols = signals[:3] + [speed]
        fig, panels = plt.subplots(len(cols), 1, sharex=True, figsize=(9, 2 * len(cols) + 1), layout="constrained")
        fig2, (left, right) = plt.subplots(1, 2, figsize=(10, 5), layout="constrained")
        for index, key in enumerate(focus):
            color = PALETTE[index % len(PALETTE)]
            selected = visible[visible["Track ID"] == key]
            for part, path in selected.groupby("Segment"):
                for ax, col in zip(panels, cols):
                    ax.plot(path[axis], path[col], lw=1.35, color=color, marker="." if len(path) == 1 else None,
                            label=f"ID {key}" if part == 0 else None)
                left.plot(path["X um"] - selected["X um"].iloc[0], selected["Y um"].iloc[0] - path["Y um"], color=color)
            left.scatter(selected["X um"].iloc[-1] - selected["X um"].iloc[0],
                         selected["Y um"].iloc[0] - selected["Y um"].iloc[-1], s=20, color=color)
            comparison = "Circularity" if "Circularity" in signals else signals[0]
            right.scatter(selected[comparison], selected[speed], s=12, alpha=.58, color=color, label=f"ID {key}")
        for ax, col in zip(panels, cols):
            ax.set_ylabel(speed_label if col == speed else col.replace("^2", "²"))
            ax.grid(axis="y", alpha=.16)
            ax.margins(x=.025)
        panels[0].set_title(f"{title}  /  {len(focus)} longest tracks")
        panels[0].legend(ncol=min(len(focus), 5), fontsize=8, frameon=False)
        panels[-1].set_xlabel(axis)
        report.plot(fig, prefix + "-features", title + " · Measurements over time")
        left.axhline(0, color="#9daeb0", lw=.6)
        left.axvline(0, color="#9daeb0", lw=.6)
        left.set_aspect("equal", adjustable="datalim")
        left.set(xlabel="ΔX (µm)", ylabel="ΔY (µm, up positive)", title="Tracks from a common origin")
        right.set(xlabel=comparison, ylabel=speed_label, title="Measurements and motion")
        right.legend(fontsize=8, frameon=False)
        report.plot(fig2, prefix + "-shape", title + " · Direction and measurements")


def run_track(report):
    series = report.request["series"]
    shape = report.data("shape") if "shape" in report.request["sources"] else None
    cover = report.data("coverage") if "coverage" in report.request["sources"] else None
    parts = {k: [] for k in ["tracks", "counts", "observations", "quality", "association"]}
    if not series:
        raise ValueError("Connect CI Trackastra Results to Track Analysis.")
    names = [s["image"] for s in series]
    if len(set(names)) != len(names) and (shape is not None or cover is not None):
        raise ValueError("Use unique image names to join shape or confluence measurements.")
    for i, job in enumerate(series):
        name = job["image"]
        prefix = f"t{i+1:03}"
        label = (report.opts.get("title", "") if len(series) == 1 else "") or name
        extra = None
        if shape is not None:
            extra = shape[shape.Image.eq(name)].copy()
            if extra.empty:
                raise ValueError(f"No tracking measurements for {name}. Connect matching Measurements.")
        area = None
        if cover is not None:
            area = cover[cover.image.eq(name)]
            if area.empty:
                raise ValueError(f"Confluence and Trackastra Results refer to different images: {name}.")
        tracking = motion(report.data(job["tracks"]), report.data(job["counts"]), report.opts,
                          pixel=job.get("pixel", 0), shape=extra, coverage=area,
                          events=report.data(job["quality"]) if "quality" in job else None)
        if i < 8:
            plot_motion(report, tracking, label[:65], prefix)
        if "movie" in job and report.opts.get("movie", True):
            report.movie(job["movie"], prefix + "-tracks", label + " · Track overlay")
        print(f"{name} · {len(tracking['tracks'])} retained tracks · {len(tracking['quality'])} review events")
        for key, targets in parts.items():
            df = tracking[key]
            if df is not None:
                df.insert(0, "Image", name)
                df.insert(0, "Series", i + 1)
                targets.append(df)
    for k, file, title in [("tracks", "Tracks", "Track summaries"), ("counts", "Timeline", "Frame summaries"),
                           ("observations", "Observations", "Measurements and motion per observation"),
                           ("quality", "Track-quality", "Track review events"),
                           ("association", "Association", "Object count and confluence")]:
        if parts[k]:
            report.table(collect(parts[k]), file, title)
    print("Angles are counterclockwise from right. Lineages restart at division. Speeds use frame intervals when elapsed time is unavailable.")
    print("Trajectory lines break at gaps. Duration, displacement and mean speed use observed endpoints, including elapsed gaps.")
    print("Review flags can reflect genuine motion or objects leaving the field. Predicted lineages require visual review.")
    if cover is not None:
        print("Coverage is compared with all tracked objects per frame. Δr correlates consecutive changes. Frames are correlated observations.")
    if len(series) > 8:
        print("Plots show the first eight series. Tables include all series.")


if __name__ == "__main__":
    report = Report(Path(sys.argv[1]))
    run_track(report)
    report.finish()
