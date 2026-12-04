using ClosedXML.Excel;
using Council.App;
using SixLabors.ImageSharp;
using SixLabors.ImageSharp.PixelFormats;

namespace Council.Dev.Tests;

public sealed class MediaStudioToolTests : IDisposable
{
    private readonly string _root = Path.Combine(Path.GetTempPath(), "jarvis-media-tests", Guid.NewGuid().ToString("N"));
    private readonly MediaStudioTool _tool;

    public MediaStudioToolTests()
    {
        Directory.CreateDirectory(_root);
        _tool = new MediaStudioTool(_root, imageClient: () => null);
    }

    public void Dispose()
    {
        if (Directory.Exists(_root))
            Directory.Delete(_root, recursive: true);
    }

    private string MakeImage(string name, int width, int height)
    {
        var path = Path.Combine(_root, name);
        using var image = new Image<Rgba32>(width, height, new Rgba32(30, 140, 220));
        image.Save(path);
        return path;
    }

    private async Task<string> Run(params (string Key, string Value)[] args)
    {
        var result = await _tool.ExecuteAsync(args.ToDictionary(a => a.Key, a => a.Value));
        Assert.True(result.Success, result.Message);
        return result.Message;
    }

    private static string SavedPath(string message) => message[(message.LastIndexOf("Saved: ", StringComparison.Ordinal) + 7)..].Trim();

    [Fact]
    public async Task Resizes_converts_crops_and_compresses_images_into_new_files()
    {
        var source = MakeImage("photo.png", 400, 200);

        var resized = SavedPath(await Run(("action", "image_resize"), ("path", source), ("width", "100")));
        var info = await Image.IdentifyAsync(resized);
        Assert.Equal((100, 50), (info.Width, info.Height));

        var converted = SavedPath(await Run(("action", "image_convert"), ("path", source), ("format", "jpg")));
        Assert.EndsWith(".jpg", converted);

        var cropped = SavedPath(await Run(("action", "image_crop"), ("path", source), ("aspect", "1:1")));
        var croppedInfo = await Image.IdentifyAsync(cropped);
        Assert.Equal(croppedInfo.Width, croppedInfo.Height);

        var compressed = SavedPath(await Run(("action", "image_compress"), ("path", source), ("max_kb", "20")));
        Assert.True(new FileInfo(compressed).Length <= 20 * 1024);

        await Run(("action", "image_adjust"), ("path", source), ("grayscale", "true"), ("brightness", "1.2"));
        Assert.True(File.Exists(source), "the original must never be changed or removed");
        Assert.All(new[] { resized, converted, cropped, compressed }, path => Assert.StartsWith(_tool.OutputFolder, path));
    }

    [Fact]
    public async Task Builds_merges_and_splits_pdfs()
    {
        var first = MakeImage("a.png", 300, 400);
        var second = MakeImage("b.png", 400, 300);
        var pdf = SavedPath(await Run(("action", "images_to_pdf"), ("paths", first + "," + second)));
        using (var document = UglyToad.PdfPig.PdfDocument.Open(pdf))
            Assert.Equal(2, document.NumberOfPages);

        var merged = SavedPath(await Run(("action", "pdf_merge"), ("paths", pdf + "," + pdf)));
        using (var document = UglyToad.PdfPig.PdfDocument.Open(merged))
            Assert.Equal(4, document.NumberOfPages);

        var extracted = SavedPath(await Run(("action", "pdf_extract_pages"), ("path", merged), ("pages", "2-3")));
        using (var document = UglyToad.PdfPig.PdfDocument.Open(extracted))
            Assert.Equal(2, document.NumberOfPages);
    }

    [Fact]
    public async Task Converts_and_edits_documents()
    {
        var markdown = Path.Combine(_root, "notes.md");
        await File.WriteAllTextAsync(markdown, "# Trip plan\n- Day 1: **Goa** beach\nBudget is 20000");

        var docx = SavedPath(await Run(("action", "doc_convert"), ("path", markdown), ("format", "docx")));
        var edited = SavedPath(await Run(("action", "docx_replace"), ("path", docx), ("find", "20000"), ("replace", "25000")));
        var appended = SavedPath(await Run(("action", "docx_append"), ("path", edited), ("content", "[\"## Packing\",\"Sunscreen\"]")));
        var text = await File.ReadAllTextAsync(SavedPath(await Run(("action", "doc_convert"), ("path", appended), ("format", "txt"))));
        Assert.Contains("Budget is 25000", text);
        Assert.Contains("Sunscreen", text);

        var pdf = SavedPath(await Run(("action", "doc_convert"), ("path", markdown), ("format", "pdf")));
        var pdfText = await File.ReadAllTextAsync(SavedPath(await Run(("action", "doc_convert"), ("path", pdf), ("format", "txt"))));
        Assert.Contains("Trip plan", pdfText);
    }

    [Fact]
    public async Task Converts_between_excel_and_csv()
    {
        var csv = Path.Combine(_root, "budget.csv");
        await File.WriteAllTextAsync(csv, "Item,Cost\nRent,15000\n\"Food, groceries\",6000\n");
        var xlsx = SavedPath(await Run(("action", "doc_convert"), ("path", csv), ("format", "xlsx")));
        using (var workbook = new XLWorkbook(xlsx))
        {
            Assert.Equal(15000, workbook.Worksheet(1).Cell(2, 2).GetDouble());
            Assert.Equal("Food, groceries", workbook.Worksheet(1).Cell(3, 1).GetString());
        }
        var back = SavedPath(await Run(("action", "doc_convert"), ("path", xlsx), ("format", "csv")));
        Assert.Contains("\"Food, groceries\",6000", await File.ReadAllTextAsync(back));
    }

    [Fact]
    public async Task Refuses_files_outside_allowed_folders_and_reports_missing_image_setup()
    {
        var outside = Path.Combine(Path.GetTempPath(), "jarvis-outside-" + Guid.NewGuid().ToString("N") + ".png");
        await File.WriteAllBytesAsync(outside, [1, 2, 3]);
        try
        {
            var result = await _tool.ExecuteAsync(new Dictionary<string, string> { ["action"] = "image_resize", ["path"] = outside, ["width"] = "10" });
            Assert.False(result.Success);
            Assert.Contains("can only open files", result.Message);
        }
        finally
        {
            File.Delete(outside);
        }

        var generate = await _tool.ExecuteAsync(new Dictionary<string, string> { ["action"] = "image_generate", ["prompt"] = "a cat" });
        Assert.False(generate.Success);
        Assert.Contains("isn't configured", generate.Message);
    }
}

public sealed class MediaStudioVideoTests : IDisposable
{
    private readonly string _root = Path.Combine(Path.GetTempPath(), "jarvis-media-video-tests", Guid.NewGuid().ToString("N"));

    public void Dispose()
    {
        if (Directory.Exists(_root))
            Directory.Delete(_root, recursive: true);
    }

    /// <summary>Runs only where FFmpeg is installed; otherwise checks the install hint.</summary>
    [Fact]
    public async Task Edits_video_with_ffmpeg_when_installed()
    {
        Directory.CreateDirectory(_root);
        var tool = new MediaStudioTool(_root, imageClient: () => null);
        var frames = new List<string>();
        for (var i = 0; i < 3; i++)
        {
            var path = Path.Combine(_root, $"slide{i}.png");
            using var image = new SixLabors.ImageSharp.Image<SixLabors.ImageSharp.PixelFormats.Rgba32>(320, 240,
                new SixLabors.ImageSharp.PixelFormats.Rgba32((byte)(i * 80), 100, 200));
            await image.SaveAsPngAsync(path);
            frames.Add(path);
        }

        var slideshow = await tool.ExecuteAsync(new Dictionary<string, string>
        {
            ["action"] = "video_from_images", ["paths"] = string.Join(",", frames), ["seconds_per_image"] = "1", ["width"] = "320", ["height"] = "240"
        });
        var ffmpegInstalled = (Environment.GetEnvironmentVariable("PATH") ?? "").Split(Path.PathSeparator)
            .Any(dir => File.Exists(Path.Combine(dir, OperatingSystem.IsWindows() ? "ffmpeg.exe" : "ffmpeg")));
        if (!ffmpegInstalled)
        {
            Assert.False(slideshow.Success);
            Assert.Contains("winget install Gyan.FFmpeg", slideshow.Message);
            return;
        }

        Assert.True(slideshow.Success, slideshow.Message);
        var video = slideshow.Message[(slideshow.Message.LastIndexOf("Saved: ", StringComparison.Ordinal) + 7)..].Trim();
        foreach (var args in new[]
                 {
                     new Dictionary<string, string> { ["action"] = "video_trim", ["path"] = video, ["start"] = "0.5", ["end"] = "2" },
                     new Dictionary<string, string> { ["action"] = "video_resize", ["path"] = video, ["preset"] = "120p" },
                     new Dictionary<string, string> { ["action"] = "video_compress", ["path"] = video, ["quality"] = "low" },
                     new Dictionary<string, string> { ["action"] = "video_convert", ["path"] = video, ["format"] = "gif" },
                     new Dictionary<string, string> { ["action"] = "video_convert", ["path"] = video, ["format"] = "webm" },
                     new Dictionary<string, string> { ["action"] = "video_thumbnail", ["path"] = video, ["time"] = "1" },
                     new Dictionary<string, string> { ["action"] = "video_mute", ["path"] = video },
                     new Dictionary<string, string> { ["action"] = "video_speed", ["path"] = video, ["factor"] = "2" },
                     new Dictionary<string, string> { ["action"] = "info", ["path"] = video }
                 })
        {
            var result = await tool.ExecuteAsync(args);
            Assert.True(result.Success, args["action"] + ": " + result.Message);
        }
    }
}
