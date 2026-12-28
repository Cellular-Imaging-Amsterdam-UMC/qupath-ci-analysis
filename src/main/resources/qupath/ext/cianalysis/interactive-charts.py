"""Render the plots and tables selected in the Interactive Analysis dialog."""

import csv
import json
import sys
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.colors import ListedColormap, Normalize
from matplotlib.cm import ScalarMappable
import numpy as np


COLORS = ("#157668", "#4868a3", "#b15149", "#79539b", "#9a691d", "#25869c")
GROUP_COLUMNS = {"CLASS": "Classification", "IMAGE": "Image"}
OBJECT_COLUMNS = ["Image", "Image group", "Classification", "Object ID", "X", "Y", "Image X (px)", "Image Y (px)"]
TITLES = {"HISTOGRAM": "Histogram", "BOX": "Box plot", "VIOLIN": "Violin plot",
          "BAR": "Bar chart", "SCATTER": "2D scatter plot", "DENSITY": "2D density plot",
          "SPATIAL": "Spatial measurement maps"}


def segments(rows, group):
    if group == "NONE":
        return {"All objects": rows}
    grouped = {}
    for row in rows:
        if group in {"IMAGE_GROUP", "GROUP_CLASS"}:
            label = row["Image group"] or "(Ungrouped)"
            if group == "GROUP_CLASS":
                label += " · " + row["Classification"]
        else:
            label = row[GROUP_COLUMNS[group]]
        grouped.setdefault(label, []).append(row)
    if len(grouped) > 40:
        raise ValueError(f"{len(grouped)} groups would make this chart unreadable. Select fewer image groups, classes or images.")
    return dict(sorted(grouped.items()))


def values(rows, column):
    return np.array([float(row[column]) for row in rows], dtype=float)


def write_chart(figure, output, stem, title):
    png, svg = stem + ".png", stem + ".svg"
    figure.savefig(output / png, dpi=175)
    figure.savefig(output / svg)
    plt.close(figure)
    return {"kind": "plot", "path": png, "svg": svg, "title": title}


def write_table(output, stem, title, columns, rows):
    name = stem + ".csv"
    with (output / name).open("w", encoding="utf-8", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(columns)
        writer.writerows(rows)
    return {"kind": "table", "path": name, "title": title}


def density_plot(rows, parts, config, title, output, stem):
    columns = min(3, len(parts))
    panels = (len(parts) + columns - 1) // columns
    figure, axes = plt.subplots(panels, columns, figsize=(5 * columns, 4.5 * panels), squeeze=False,
                                sharex=True, sharey=True, layout="constrained")
    x, y = values(rows, "X"), values(rows, "Y")
    bounds = (x.min(), x.max(), y.min(), y.max())
    if bounds[0] == bounds[1] or bounds[2] == bounds[3]:
        bounds = tuple(v for a, b in ((bounds[0], bounds[1]), (bounds[2], bounds[3]))
                       for v in ((a - 0.5, b + 0.5) if a == b else (a, b)))
    plots, table = [], []
    for axis, (label, points) in zip(axes.flat, parts.items()):
        bins = axis.hexbin(values(points, "X"), values(points, "Y"), gridsize=config["bins"],
                           extent=bounds, mincnt=1, cmap="viridis")
        plots.append(bins)
        axis.set(xlabel=config["x"], ylabel=config["y"], title=label)
        table.extend((label, cx, cy, int(count)) for (cx, cy), count in zip(bins.get_offsets(), bins.get_array()))
    for axis in list(axes.flat)[len(parts):]:
        axis.set_visible(False)
    maximum = max((float(np.max(p.get_array())) for p in plots if len(p.get_array())), default=1)
    for plot in plots:
        plot.set_clim(0, maximum)
    figure.colorbar(plots[0], ax=list(axes.flat)[:len(parts)], label="Objects per bin")
    figure.suptitle(title)
    return [write_chart(figure, output, stem, title),
            write_table(output, stem, title + " · density bins", ["Group", config["x"], config["y"], "Count"], table)]


def matching(config, sample):
    cmp = {"GT": np.greater, "GE": np.greater_equal, "LT": np.less, "LE": np.less_equal}
    return cmp[config.get("comparison", "GT")](sample, config.get("threshold", 0))


def criterion(config):
    sign = {"GT": ">", "GE": "≥", "LT": "<", "LE": "≤"}[config.get("comparison", "GT")]
    return f"{config['x']} {sign} {config.get('threshold', 0):g}"


def by_image(points):
    images = {}
    for p in points:
        images.setdefault(p["Image index"], []).append(p)
    return images.values()


def count(points):
    # A blank ID records an included field with no objects of the selected classes.
    return sum(p.get("Object ID", "present") != "" for p in points)


def time_series(rows, config, output, stem):
    from collections import defaultdict
    frames = [r for r in rows if not r["Object ID"]]
    measured = [r for r in rows if r["Object ID"]]
    if not frames:
        raise ValueError("No timeline was found. Check the image selection.")
    physical = all(r["Minutes"] for r in frames)
    key = "Minutes" if physical else "Frame"
    summary = config["summary"]
    ylabel = "Objects" if summary == "COUNT" else summary.title() + " · " + config["x"]
    title = config["title"] or ylabel + " over time"
    parts = segments(measured, config["group"])
    if config["group"] not in ("CLASS", "GROUP_CLASS"):
        for name in segments(frames,config["group"]):
            parts.setdefault(name,[])
    if not parts:
        raise ValueError("No objects match the selected classes.")
    table=[]
    fig,ax=plt.subplots(figsize=(9,5),layout="constrained")
    for i,(name,points) in enumerate(parts.items()):
        members={r["Image index"] for r in points}
        if config["group"] in ("CLASS","NONE"):
            members={r["Image index"] for r in frames}
        elif config["group"]=="IMAGE_GROUP":
            members={r["Image index"] for r in frames if (r["Image group"] or "(Ungrouped)")==name}
        elif config["group"]=="IMAGE":
            members={r["Image index"] for r in frames if r["Image"]==name}
        samples=defaultdict(list)
        for r in points:
            samples[(r["Image index"],r["Frame"])].append(1 if summary=="COUNT" else float(r["X"]))
        grouped=defaultdict(list)
        for row in frames:
            if row["Image index"] not in members: continue
            t=float(row[key])
            v=samples[row["Image index"],row["Frame"]]
            grouped[t].extend(v)
        x=sorted(grouped)
        y=[len(grouped[t]) if summary=="COUNT" else
           (np.median if summary=="MEDIAN" else np.mean)(grouped[t]) if grouped[t] else np.nan for t in x]
        for t,v in zip(x,y):
            table.append([name,t,len(grouped[t]),v if np.isfinite(v) else ""])
        ax.plot(x,y,label=name,lw=2,marker="o" if len(x)<35 else None,color=COLORS[i%len(COLORS)])
    ax.set_xlabel("Elapsed time (min)" if physical else "Frame (1-based)")
    ax.set_ylabel(ylabel)
    ax.set_title(title,loc="left",weight="bold")
    if summary=="COUNT": ax.set_ylim(bottom=0)
    if len(parts)>1:ax.legend(frameon=False)
    ax.grid(axis="y",alpha=.18)
    return [write_chart(fig,output,stem,title),write_table(output,stem,title+" · time series",["Group",key,"N",ylabel],table)]


def superplot(rows, config, output, stem):
    """Field summaries -> equal-weight technical replicates -> biological means."""
    from collections import defaultdict
    from matplotlib.lines import Line2D

    unit = config.get("unit", "OBJECT")
    axis = config.get("axis", "LINEAR")
    groups = defaultdict(lambda: defaultdict(lambda: defaultdict(list)))
    for row in rows:
        key = tuple((row.get(k) or "").strip() for k in ("Condition", "Biological replicate", "Technical replicate"))
        if not all(key):
            raise ValueError(f"{row.get('Image', 'Image')}: incomplete SuperPlot design. Set condition and replicate IDs.")
        condition, bio, tech = key
        groups[condition][bio][tech].append(row)
    if len(groups) > 24:
        raise ValueError("Select at most 24 conditions to keep SuperPlots readable.")
    labels = sorted(groups)
    bios = sorted({b for g in groups.values() for b in g})
    palette = plt.get_cmap("tab20" if len(bios) > 10 else "tab10")
    colors = {key: COLORS[i] if len(bios)<=len(COLORS) else palette(i % palette.N) for i, key in enumerate(bios)}
    fig, ax = plt.subplots(figsize=(max(7.5, len(labels)*1.48+2), 5.7), layout="constrained")
    rng = np.random.default_rng(42)
    export, ticks = [], []
    ylabel = {"IMAGE_COUNT": "Objects per image", "IMAGE_POSITIVE": criterion(config) if unit=="IMAGE_POSITIVE" else ""}.get(unit,config.get("x",""))
    if axis=="PERCENT":
        ylabel += " (%)"
    elif axis=="FRACTION":
        ylabel += " (fraction)"
    show_raw = unit=="OBJECT"
    for j, condition in enumerate(labels):
        means=[]
        for i,bio in enumerate(sorted(groups[condition])):
            color=colors[bio]
            x = j + (i-(len(groups[condition])-1)/2)*.64/max(1,len(groups[condition]))
            width = .20/max(1,len(groups[condition]))
            tech_means=[]
            tech_groups=sorted(groups[condition][bio].items())
            for ti,(tech, samples) in enumerate(tech_groups):
                fields=[]
                for rows_one in by_image(samples):
                    objs = [p for p in rows_one if p["Object ID"]]
                    if unit=="IMAGE_COUNT":
                        score = float(len(objs))
                    else:
                        v=values(objs,"X")
                        if not len(v):continue
                        if unit=="IMAGE_POSITIVE":
                            matched=matching(config,v)
                            score=float(np.mean(matched))
                        else:
                            if axis in ("PERCENT","FRACTION") and ((v<0).any() or (v>1).any()):
                                raise ValueError("Percent and fraction require values from 0 to 1.")
                            score=float(np.mean(v))
                    scale=100 if axis=="PERCENT" else 1
                    score*=scale
                    if axis=="LOG" and (score<=0 or (show_raw and (v<=0).any())):
                        raise ValueError("A log-scale SuperPlot requires positive values.")
                    points=(v*scale) if show_raw else np.array([score])
                    if len(points)>1500:
                        points=rng.choice(points,1500,replace=False)
                    ax.scatter(x+rng.uniform(-width,width,len(points)), points, c=[color],
                               s=8 if show_raw else 16, alpha=.19 if show_raw else .52, linewidths=0)
                    fields.append(score)
                    export.append([condition,bio,tech,rows_one[0]["Image"],len(objs),score,"","", "", "", "Field"])
                if fields:
                    m=float(np.mean(fields))
                    tech_means.append(m)
                    offsets=np.linspace(-width,width,len(tech_groups)+len(tech_groups)%2)
                    offset=offsets[ti+int(len(tech_groups)%2==1 and ti>=len(tech_groups)//2)]
                    ax.scatter(x+offset,m,s=46,marker="D",edgecolors=[color],facecolors="white",linewidth=1.5,zorder=3)
                    export.append([condition,bio,tech,"","","",m,"","",len(fields),"Technical"])
            if tech_means:
                m=float(np.mean(tech_means))
                means.append(m)
                ax.scatter(x,m,c=[color],s=118,edgecolors="white",linewidth=1.3,zorder=4)
                export.append([condition,bio,"","","","","",m,"",len(tech_means),"Biological"])
        if not means:
            raise ValueError("No measured objects in "+condition)
        mean=float(np.mean(means))
        ax.hlines(mean,j-.34,j+.34,color="#17332e",lw=1.7,zorder=2)
        if len(means)>1:
            sd=float(np.std(means,ddof=1))
            if axis!="LOG" or mean>sd:ax.errorbar(j,mean,yerr=sd,color="#17332e",capsize=6,zorder=3)
        ticks.append(f"{condition}\nn = {len(means)}")
        export.append([condition,"","","","","","","",mean,len(means),"Condition"])
    title=config.get("title") or "SuperPlot · "+ylabel
    ax.set(ylabel=ylabel.replace("um^2","µm²").replace("µm^2","µm²"),xlim=(-.55,len(labels)-.45))
    ax.set_title(title,loc="left",weight="bold",color="#143d3d",pad=14)
    ax.set_xticks(range(len(labels)),ticks,rotation=25 if len(labels)>4 else 0)
    if axis=="LOG":ax.set_yscale("log")
    elif axis in ("PERCENT","FRACTION"):ax.set_ylim(bottom=min(0,ax.get_ylim()[0]))
    ax.set_axisbelow(True)
    ax.grid(axis="y",alpha=.22)
    bio_label="Biological replicate"
    legend=[Line2D([],[],marker="o",lw=0,color="#547879",ms=4,label=("Object¹" if show_raw else "Image")),
            Line2D([],[],marker="D",lw=0,color="#547879",mfc="none",ms=6,label="Technical replicate"),
            Line2D([],[],lw=2,color="#17332e",label="Mean ± SD (n ≥ 2)")]
    if len(bios)<=12:
        legend.extend(Line2D([],[],marker="o",lw=0,color=colors[b],ms=8,label=bio_label+" · "+b) for b in bios)
    else:
        legend.append(Line2D([],[],marker="o",lw=0,color="#547879",ms=8,label=bio_label))
    ax.legend(handles=legend,loc="upper center",bbox_to_anchor=(.5,-.17 if len(labels)<=4 else -.29),ncol=3,fontsize=8,frameon=False)
    if show_raw:fig.supxlabel("¹ Up to 1,500 dots per field. Means use all measured objects.",fontsize=8)
    return [write_chart(fig,output,stem,title),
            write_table(output,stem,title+" · replicate summaries",["Condition","Biological replicate","Technical replicate",
                "Image","Objects","Field value","Technical mean","Biological mean","Condition mean","N contributing units","Level"],export)]


def autocorrelation(rows, config, output, stem):
    """Lag correlation of the frame means, normalized by zero-lag power."""
    title = config.get("title") or config["x"]+" · autocorrelation"
    images = list(by_image(rows))
    if len(images)>24:
        raise ValueError("Select at most 24 images for autocorrelation.")
    table=[]
    fig,ax=plt.subplots(figsize=(8,5), layout="constrained")
    physical=all(row["Minutes"] for row in rows if not row["Object ID"])
    for series in images:
        frames = [p for p in series if not p["Object ID"]]
        samples = {}
        for p in series:
            if p["Object ID"]:
                samples.setdefault(p["Frame"],[]).append(float(p["X"]))
        if len(frames)<3 or any(f["Frame"] not in samples for f in frames):
            raise ValueError("Autocorrelation requires measurements at every time point and at least three frames.")
        delta = np.diff([float(p["Minutes"])*60 if physical else int(p["Frame"]) for p in frames])
        if delta[0]<=0 or not np.allclose(delta,delta[0],rtol=1e-5,atol=1e-6):
            raise ValueError("Autocorrelation requires equally spaced frames.")
        y = np.array([np.mean(samples[f["Frame"]]) for f in frames])
        y-=y.mean()
        norm = np.dot(y,y)
        if norm<=0:raise ValueError("Autocorrelation is undefined for a constant signal.")
        lags=np.arange(min(len(y),config.get("bins",40)+1))
        corr=[np.dot(y[:len(y)-lag],y[lag:])/norm for lag in lags]
        t=lags*delta[0]
        label=frames[0]["Image"]
        table.extend([label,lag,v,len(y)-i] for i,(lag,v) in enumerate(zip(t,corr)))
        ax.plot(t,corr,lw=2,label=label)
    xlabel="Lag (s)" if physical else "Lag (frames)"
    ax.set(title=title,xlabel=xlabel,ylabel="Autocorrelation")
    ax.grid(alpha=.22)
    if len(images)>1:ax.legend(fontsize=8)
    return [write_chart(fig,output,stem,title),write_table(output,stem,title+" · lag values",
                                                          ["Image",xlabel,"ACF","Pairs"],table)]


def regular(rows, config, output, stem):
    if config["plot"]=="AUTOCORRELATION":return autocorrelation(rows,config,output,stem)
    if config["plot"]=="SUPERPLOT":return superplot(rows,config,output,stem)
    if config["plot"]=="TIME": return time_series(rows,config,output,stem)
    kind = config["plot"]
    title = config["title"] or TITLES[kind]
    x_name, y_name = config["x"], config["y"]
    group = config["group"]
    parts = segments(rows, group)
    if kind == "DENSITY":
        return density_plot(rows, parts, config, title, output, stem)
    scale = config.get("axis", "LINEAR")
    share = scale in ("PERCENT", "FRACTION")
    factor = 100 if scale == "PERCENT" else 1
    suffix = {"LINEAR": "", "LOG": " (log scale)", "PERCENT": " (%)", "FRACTION": " (fraction)"}[scale]

    def scaled(numbers):
        arr = np.asarray(numbers)
        if share and (np.any(arr < 0) or np.any(arr > 1)):
            raise ValueError(f"{title} needs proportions from 0 to 1. Choose Linear or a per-image threshold.")
        if scale == "LOG" and np.any(arr <= 0):
            raise ValueError(f"{title} has zero or negative values. Choose Linear to retain all observations.")
        return arr * factor

    category_plot = kind in {"BOX", "VIOLIN", "BAR"}
    width = max(7.5, len(parts) * 0.30) if category_plot else 7.5
    fig, axis = plt.subplots(figsize=(width, 5), layout="constrained")
    if scale == "LOG":
        axis.set_yscale("log")
    labels = list(parts)
    color = [COLORS[i % len(COLORS)] for i in range(len(parts))]
    headers = [f"X ({x_name})" if column == "X" and x_name else f"Y ({y_name})"
               if column == "Y" and y_name else column for column in OBJECT_COLUMNS]
    table = ([row[k] for k in OBJECT_COLUMNS] for row in rows)
    if kind == "HISTOGRAM":
        edges = np.histogram_bin_edges(values(rows, "X"), bins=config["bins"])
        headers, table = ["Group", "Bin start", "Bin end", "Count"], []
        ylabel = ("Within group" if share else "Object count") + suffix
        if share:
            headers.append(ylabel)
        for (label, series), fill in zip(parts.items(), color):
            counts, _ = np.histogram(values(series, "X"), bins=edges)
            heights = counts * factor / len(series) if share else counts
            axis.bar(edges[:-1], heights, width=np.diff(edges), align="edge", alpha=0.56, color=fill, label=label)
            for left, right, n, h in zip(edges, edges[1:], counts, heights):
                table.append([label, left, right, int(n)] + ([h] if share else []))
        axis.set(xlabel=x_name, ylabel=ylabel)
    elif kind in {"BOX", "VIOLIN"}:
        unit = config.get("unit", "OBJECT")
        ylabel = {"OBJECT": x_name, "IMAGE_MEAN": "Image mean · " + x_name,
                  "IMAGE_POSITIVE": "Per image · " + criterion(config), "IMAGE_COUNT": "Objects per image"}[unit] + suffix
        if unit == "OBJECT":
            data = [scaled(values(series, "X")) for series in parts.values()]
            if share:
                headers[4] = ylabel
                table = ([float(row[k])*factor if k == "X" else row[k] for k in OBJECT_COLUMNS] for row in rows)
            if set(values(rows, "X")) <= {0, 1}:
                axis.set_xlabel("Binary data · choose per-image threshold shares to compare fields", color="#6c4a28")
        else:
            data, table = [], []
            headers = ["Group", "Image"] + ([] if unit=="IMAGE_COUNT" else ["Objects"]) + (["Matching"] if unit == "IMAGE_POSITIVE" else []) + [ylabel]
            for label, series in parts.items():
                observations = []
                for field in by_image(series):
                    n = count(field)
                    row = [label, field[0]["Image"]] + ([] if unit=="IMAGE_COUNT" else [n])
                    if unit == "IMAGE_COUNT":
                        value = n
                    elif unit == "IMAGE_POSITIVE":
                        hits = int(matching(config, values(field,"X")).sum())
                        value = hits / n
                        row.append(hits)
                    else:
                        value = np.mean(values(field, "X"))
                    observations.append(value)
                    table.append(row + [value * factor])
                data.append(scaled(observations))
        positions = range(1, len(data) + 1)
        if kind == "BOX":
            boxes = axis.boxplot(data, positions=list(positions), patch_artist=True, showfliers=unit=="OBJECT", medianprops={"color":"#193e42","linewidth":1.8})
            for box, fill in zip(boxes["boxes"], color):
                box.set(facecolor=fill, alpha=0.65)
        else:
            for index, (sample, fill) in enumerate(zip(data, color), 1):
                if unit != "OBJECT" and (len(sample) < 5 or np.ptp(sample)==0):
                    axis.hlines(np.median(sample),index-.22,index+.22,color=fill,lw=2.2)
                elif len(sample) < 2 or np.all(sample == sample[0]):
                    axis.scatter(index, sample[0], color=fill, zorder=3)
                else:
                    violin = axis.violinplot(sample, positions=[index], showmedians=True)
                    violin["bodies"][0].set_facecolor(fill)
        axis.set_xticks(list(positions), labels)
        if unit != "OBJECT":
            for i, (sample, fill) in enumerate(zip(data,color),1):
                offsets=np.linspace(-.14,.14,len(sample)) if len(sample)>1 else [0]
                axis.scatter(i+np.array(offsets),sample,color=fill,edgecolor="white",linewidth=.9,s=42,zorder=4)
            axis.set_xlabel("One dot per image" + (" · median only for groups below five images" if kind=="VIOLIN" else ""))
        axis.set(ylabel=ylabel)
    elif kind == "BAR":
        summary = config["summary"]
        if summary == "COUNT":
            numbers = [count(series) for series in parts.values()]
            if share:
                total=sum(numbers)
                if not total:
                    raise ValueError("No matching objects for the denominator.")
                numbers = [n/total for n in numbers]
            ylabel = "Object count"
        else:
            statistic = np.mean if summary == "MEAN" else np.median
            numbers = [statistic(values(series, "X")) for series in parts.values()]
            ylabel = f"{summary.title()} · {x_name}"
        numbers = scaled(numbers)
        ylabel = ("Share of objects" if share and summary=="COUNT" else ylabel) + suffix
        if summary == "COUNT":
            headers = ["Group", ylabel]
            table = list(zip(labels, numbers))
        else:
            headers = ["Group", "Objects", ylabel]
            table = [(label, len(parts[label]), height) for label, height in zip(labels, numbers)]
        axis.bar(labels, numbers, color=color)
        axis.set(ylabel=ylabel)
    elif kind == "SCATTER":
        for (label, series), fill in zip(parts.items(), color):
            axis.scatter(values(series, "X"), scaled(values(series, "Y")), s=11, alpha=0.6,
                         linewidths=0, rasterized=len(series) > 50000, color=fill, label=label)
        axis.set(xlabel=x_name, ylabel=y_name + suffix)
        if share:
            headers[5] = y_name + suffix
            table = ([float(row[k])*factor if k == "Y" else row[k] for k in OBJECT_COLUMNS] for row in rows)
    if not category_plot and group != "NONE":
        axis.legend(loc="best", frameon=False, fontsize="small")
    if category_plot and (len(labels) > 4 or any(len(label) > 12 for label in labels)):
        plt.setp(axis.get_xticklabels(), rotation=35, ha="right")
    axis.set_title(title, loc="left")
    axis.grid(alpha=0.2, axis="y")
    axis.set_axisbelow(True)
    return [write_chart(fig, output, stem, title),
            write_table(output, stem, title + " · plot data", headers, table)]


def spatial(rows, config, root, output, maps, stem):
    items = []
    for index, image in enumerate(maps, 1):
        figure, axis = plt.subplots(figsize=(8, 6), layout="constrained")
        width, height = image["width"], image["height"]
        axis.imshow(plt.imread(root / image["path"]), extent=(0, width, height, 0), origin="upper")
        start, end = image["min"], image["max"]
        palette = image["palette"] if start < end else list(reversed(image["palette"]))
        scale = ScalarMappable(norm=Normalize(vmin=min(start, end), vmax=max(start, end)),
                               cmap=ListedColormap(palette))
        figure.colorbar(scale, ax=axis, label=config["x"], shrink=0.82)
        title = f"{config['title'] or TITLES['SPATIAL']} · {image['name']}"
        if image["group"]:
            title += f" · {image['group']}"
        axis.set(xlim=(0, width), ylim=(height, 0), xlabel="X (px)", ylabel="Y (px)")
        axis.set_title(f"{title} · Z {config['z']}, T {config['t']}", loc="left")
        key = f"{stem}-map-{index}"
        items.append(write_chart(figure, output, key, title))
        data = (row for row in rows if int(row["Image index"]) == image["index"]
                and (not image["group"] or row["Classification"] == image["group"]))
        columns = ["Image", "Image group", "Classification", "Object ID", "Image X (px)", "Image Y (px)"]
        rows_out = ((*[row[k] for k in columns], row["X"],
                     not config["excludeOutside"] or min(start, end) <= float(row["X"]) <= max(start, end))
                    for row in data)
        items.append(write_table(output, key, title + " · measurements", columns + [config["x"], "Displayed"], rows_out))
    if not items:
        raise ValueError("No matching object measurements on the selected Z slice and timepoint.")
    return items


def positivity(rows, config, output, stem):
    """Pool finite measured objects. Missing measurements are never negatives."""
    from matplotlib.patches import FancyBboxPatch
    import re
    from collections import defaultdict

    fraction=config.get("axis")=="FRACTION" and config["plot"]=="POSITIVE"
    full=1 if fraction else 100
    unit="fraction" if fraction else "%"
    def tally(points):
        n = len(points)
        pos = int(matching(config, values(points,"X")).sum())
        return len({p["Image index"] for p in points}), n, pos, pos * full / n

    measurement = config["x"]
    title = config["title"] or (criterion(config) + " (" + unit + ")")
    if config["plot"] == "POSITIVE":
        parts = segments(rows, config["group"])
        fig, ax = plt.subplots(figsize=(11, max(3.5, len(parts)*0.55 + 1.5)), constrained_layout=True)
        result = []
        for i, (name, points) in enumerate(parts.items()):
            fields, n, pos, pct = tally(points)
            result.append([name, fields, n, pos, pct])
            ax.barh(i, pct, height=.62, color=COLORS[0])
            by_field = defaultdict(list)
            for point in points:
                by_field[point["Image index"]].append(point)
            if fields > 1:
                ax.scatter([tally(p)[3] for p in by_field.values()],
                           [i + ((j % 5)-2)*.07 for j in range(fields)],
                           edgecolors="#153f40", facecolors="white", s=32, zorder=3)
        ax.set_yticks(range(len(parts)), list(parts))
        ax.invert_yaxis()
        ax.set_xlim(left=0, right=min(full,max(.05*full,ax.get_xlim()[1]*1.05)))
        for i, row in enumerate(result):
            ax.text(1.015,i,f"{row[-1]:.4f}" if fraction else f"{row[-1]:.2f}%",transform=ax.get_yaxis_transform(),va="center",weight="bold")
        ax.set_title(title, loc="left", weight="bold", pad=15)
        ax.set_xlabel(f"{criterion(config)} ({unit})   ·   bars pool objects, dots show individual images")
        ax.set_axisbelow(True)
        ax.grid(axis="x", alpha=.18)
        return [write_chart(fig, output, stem, title), write_table(output, stem, title,
                ["Group", "Images", "Measured", "Positive", "Fraction" if fraction else "Percent"], result)]

    plates = defaultdict(lambda: defaultdict(list))
    for p in rows:
        well = re.fullmatch(r"([A-Z]{1,2})0*([1-9][0-9]?)", p["Well"].strip().upper())
        if not well:
            raise ValueError("Plate heatmaps require HCS well metadata (for example A01) on each image.")
        letters, col = well.groups()
        y = 0
        for char in letters:
            y = y*26 + ord(char)-64
        if y > 32 or int(col)>48:
            raise ValueError("Plate heatmaps support up to 32 rows and 48 columns.")
        plates[p["Plate"]][(y,int(col))].append(p)
    if len(plates)>32:
        raise ValueError("Choose at most 32 plates.")
    limit = min(100,max(5,np.ceil(max(tally(p)[3] for wells in plates.values() for p in wells.values())/5)*5))
    norm = Normalize(0,limit)
    cmap = plt.get_cmap("viridis")
    items=[]
    for number,(plate,wells) in enumerate(sorted(plates.items()),1):
        dim=max(max(x, (y*3+1)//2) for y,x in wells)
        width=next(w for w in (6,12,24,48) if w>=dim)
        height=2*width//3
        labels=[chr(65+i) if i<26 else 'A'+chr(65+i-26) for i in range(height)]
        fig, ax = plt.subplots(figsize=(max(9,width*.65),max(6,height*.68)), constrained_layout=True)
        ax.set(xlim=(0,width),ylim=(height,0),aspect="equal")
        ax.set_xticks(np.arange(width)+.5,[str(i+1) for i in range(width)])
        ax.set_yticks(np.arange(height)+.5,labels)
        ax.xaxis.tick_top()
        ax.tick_params(length=0,pad=7)
        ax.set_frame_on(False)
        result=[]
        for y in range(height):
            for x in range(width):
                points=wells.get((y+1,x+1))
                color="#e7edec"
                if points:
                    fields,n,pos,pct=tally(points)
                    color=cmap(norm(pct))
                    result.append([plate,labels[y]+f"{x+1:02d}",fields,n,pos,pct])
                    ax.text(x+.5,y+.5,f"{pct:.1f}",ha="center",va="center",weight="bold",
                            fontsize=10 if width>12 else 13,color="white" if norm(pct)<.55 else "#123234")
                ax.add_patch(FancyBboxPatch((x+.04,y+.04),.92,.92,boxstyle="round,pad=0,rounding_size=0.13",
                                             facecolor=color,edgecolor="none"))
        key=stem if len(plates)==1 else f"{stem}-{number:02d}"
        heading=title+(" · "+plate if plate else "")
        ax.set_title(heading,loc="left",weight="bold",pad=16)
        ax.set_xlabel(criterion(config)+"   ·   grey = no measured objects   ·   wells pool included fields",labelpad=12)
        fig.colorbar(ScalarMappable(norm=norm,cmap=cmap),ax=ax,shrink=.8,label="Positive objects (%)")
        items.extend([write_chart(fig,output,key,heading),write_table(output,key,heading,
                      ["Plate","Well","Images","Measured","Positive","Percent"],result)])
    return items


def main(path):
    root = path.parent
    request = json.loads(path.read_text(encoding="utf-8"))
    matplotlib.rcParams.update({"axes.spines.top": False, "axes.spines.right": False, "svg.fonttype": "none"})
    output = root / "output"
    total_items = sum(2 * (len(chart["maps"]) if chart["config"]["plot"] == "SPATIAL" else 1)
                      for chart in request["charts"])
    if total_items > 64:
        raise ValueError("This run would create more than 64 result files. Choose fewer images, class maps or plots.")
    items = []
    for number, chart in enumerate(request["charts"], 1):
        config = chart["config"]
        source = root / request["sources"][chart["source"]]["path"]
        with source.open(encoding="utf-8", newline="") as stream:
            rows = list(csv.DictReader(stream, delimiter="\t"))
        if not rows:
            raise ValueError(f"Plot {number} has no matching objects. Check its image groups, classes, measurements or Z/T plane.")
        stem = f"plot-{number:02d}"
        if config["plot"] in ("POSITIVE", "PLATE_POSITIVE"):
            items.extend(positivity(rows, config, output, stem))
        elif config["plot"] == "SPATIAL":
            items.extend(spatial(rows, config, root, output, chart["maps"], stem))
        else:
            items.extend(regular(rows, config, output, stem))
        if len(items)>64:
            raise ValueError("Choose fewer plots or plates (maximum 64 items).")
        print(f"Plot {number} · {len(rows):,} objects")
    (output / "results.json").write_text(json.dumps({"version": 1, "items": items}), encoding="utf-8")


if __name__ == "__main__":
    try:
        main(Path(sys.argv[1]))
    except ValueError as error:
        raise SystemExit(str(error))
