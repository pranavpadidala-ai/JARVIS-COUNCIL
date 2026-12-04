using Council.App;
using Council.App.Chat;
using Council.Core.Models;
using Council.Core.Providers;

namespace Council.Dev.Tests;

public sealed class ChatThreadStoreTests
{
    [Fact]
    public async Task SaveAsync_and_ListAsync_round_trip_threads_newest_and_pinned_first()
    {
        var directory = Path.Combine(Path.GetTempPath(), "jarvis-chat-threads-tests", Guid.NewGuid().ToString("N"));
        try
        {
            var store = new ChatThreadStore(directory);
            var older = new ChatThread { Title = "Older", UpdatedAt = DateTimeOffset.Now.AddDays(-3) };
            older.Messages.Add(new ChatThreadMessage { Role = "user", Content = "first question" });
            older.Messages.Add(new ChatThreadMessage { Role = "assistant", Content = "first answer", Model = "mock" });
            var newer = new ChatThread { Title = "Newer", UpdatedAt = DateTimeOffset.Now };
            var pinned = new ChatThread { Title = "Pinned", UpdatedAt = DateTimeOffset.Now.AddDays(-10), Pinned = true };

            await store.SaveAsync(older);
            await store.SaveAsync(newer);
            await store.SaveAsync(pinned);

            var threads = await store.ListAsync();

            Assert.Equal(["Pinned", "Newer", "Older"], threads.Select(thread => thread.Title));
            var restored = threads.Single(thread => thread.Id == older.Id);
            Assert.Equal(2, restored.Messages.Count);
            Assert.Equal("first answer", restored.Messages[1].Content);
            Assert.Equal("mock", restored.Messages[1].Model);

            if (OperatingSystem.IsWindows())
            {
                var raw = await File.ReadAllTextAsync(Path.Combine(directory, older.Id + ".chat"));
                Assert.DoesNotContain("first question", raw);
            }

            await store.DeleteAsync(older.Id);
            Assert.DoesNotContain(await store.ListAsync(), thread => thread.Id == older.Id);
        }
        finally
        {
            if (Directory.Exists(directory))
                Directory.Delete(directory, recursive: true);
        }
    }

    [Fact]
    public async Task SaveAsync_rejects_ids_that_could_escape_the_chat_folder()
    {
        var store = new ChatThreadStore(Path.Combine(Path.GetTempPath(), "jarvis-chat-threads-tests", Guid.NewGuid().ToString("N")));
        await Assert.ThrowsAsync<ArgumentException>(() => store.SaveAsync(new ChatThread { Id = "..\\evil" }));
    }

    [Theory]
    [InlineData("  how do   I\nbuild this?  ", "How do I build this?")]
    [InlineData("/memories", "Memories")]
    [InlineData("", "New chat")]
    public void SuggestTitle_creates_short_sidebar_titles(string prompt, string expected) =>
        Assert.Equal(expected, ChatThreadStore.SuggestTitle(prompt));

    [Fact]
    public void SuggestTitle_truncates_long_prompts()
    {
        var title = ChatThreadStore.SuggestTitle(new string('a', 200));
        Assert.True(title.Length <= 48);
        Assert.EndsWith("…", title);
    }

    [Fact]
    public async Task ResetActiveConversation_replaces_model_context_with_the_selected_thread()
    {
        var directory = Path.Combine(Path.GetTempPath(), "jarvis-chat-threads-tests", Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(directory);
        try
        {
            var provider = new CapturingProvider();
            var assistant = new ToolCallingAssistant(provider, directory);

            await assistant.ProcessMessageAsync("message in the first chat");
            assistant.ResetActiveConversation(
            [
                new AIMessage("user", "resumed question"),
                new AIMessage("assistant", "resumed answer"),
                new AIMessage("system", "ignored")
            ]);
            await assistant.ProcessMessageAsync("follow-up");

            var sent = provider.LastRequest!.Messages.Select(message => message.Content).ToList();
            Assert.Contains("resumed question", sent);
            Assert.Contains("resumed answer", sent);
            Assert.DoesNotContain("message in the first chat", sent);
            Assert.DoesNotContain("ignored", sent);

            assistant.ResetActiveConversation();
            await assistant.ProcessMessageAsync("brand new chat");
            sent = provider.LastRequest!.Messages.Select(message => message.Content).ToList();
            Assert.DoesNotContain("resumed question", sent);
        }
        finally
        {
            Directory.Delete(directory, recursive: true);
        }
    }

    private sealed class CapturingProvider : IAIProvider
    {
        public string Name => "Capturing";
        public AIRequest? LastRequest { get; private set; }

        public Task<AIResponse> AskAsync(AIRequest request, CancellationToken cancellationToken = default)
        {
            LastRequest = request;
            return Task.FromResult(new AIResponse(Name, """{"type":"message","content":"ok"}""", "capture"));
        }
    }

    [Fact]
    public async Task Temporary_threads_are_never_written_to_disk()
    {
        var directory = Path.Combine(Path.GetTempPath(), "jarvis-chat-threads-tests", Guid.NewGuid().ToString("N"));
        try
        {
            var store = new ChatThreadStore(directory);
            var thread = new ChatThread { Title = "Secret", Temporary = true };
            thread.Messages.Add(new ChatThreadMessage { Role = "user", Content = "don't keep this" });
            await store.SaveAsync(thread);
            Assert.Empty(await store.ListAsync());
        }
        finally
        {
            if (Directory.Exists(directory))
                Directory.Delete(directory, recursive: true);
        }
    }

    [Fact]
    public void ToMarkdown_includes_title_speakers_and_content()
    {
        var thread = new ChatThread { Title = "Trip plan" };
        thread.Messages.Add(new ChatThreadMessage { Role = "user", Content = "Plan Goa" });
        thread.Messages.Add(new ChatThreadMessage { Role = "assistant", Content = "**Day 1** beach", Model = "gemini" });

        var markdown = ChatThreadStore.ToMarkdown(thread);

        Assert.StartsWith("# Trip plan", markdown);
        Assert.Contains("## You", markdown);
        Assert.Contains("## JARVIS (gemini)", markdown);
        Assert.Contains("**Day 1** beach", markdown);
    }

    [Fact]
    public async Task PersonalizationStore_round_trips_and_builds_instructions()
    {
        var path = Path.Combine(Path.GetTempPath(), "jarvis-chat-threads-tests", Guid.NewGuid().ToString("N"), "p.dat");
        try
        {
            var store = new PersonalizationStore(path);
            Assert.True((await store.LoadAsync()).IsEmpty);
            await store.SaveAsync(new Personalization { Name = " Pranav ", Style = "Be brief." });
            var loaded = await store.LoadAsync();
            Assert.Equal("Pranav", loaded.Name);
            var instructions = loaded.ToInstructions();
            Assert.Contains("Call the user: Pranav", instructions);
            Assert.Contains("How to respond: Be brief.", instructions);
            await store.SaveAsync(new Personalization());
            Assert.False(File.Exists(path));
        }
        finally
        {
            var directory = Path.GetDirectoryName(path)!;
            if (Directory.Exists(directory))
                Directory.Delete(directory, recursive: true);
        }
    }
}
