using System.IdentityModel.Tokens.Jwt;
using System.Net;
using System.Net.Http.Json;
using System.Security.Claims;

using BarkCloud.GrpcServer.XAuth;
using BarkCloud.Proto.Configuration;
using BarkCloud.Proto.Files;
using BarkCloud.Proto.Identity;
using BarkCloud.Proto.Torrent;
using BarkCloud.Shared.Identity;
using BarkCloud.TestKit;
using BarkCloud.Web.Auth;
using BarkCloud.Web.Endpoints;
using BarkCloud.Web.Infrastructure;

using Google.Protobuf.WellKnownTypes;
using Grpc.Core;

using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;
using Microsoft.Extensions.Logging.Abstractions;
using Microsoft.IdentityModel.Tokens;

namespace BarkCloud.Web.Tests.Endpoints;

public sealed class SearchEndpointsTests : IDisposable
{
    private readonly RsaJwtTestKeys _keys = new();

    [Fact]
    public async Task FilterOptionsRequireAuthenticationAndSearchFiltersSkipTrashAndTorrentClients()
    {
        var files = new Mock<SearchApi.SearchApiClient>(MockBehavior.Strict);
        files.Setup(x => x.GetSearchFilterOptionsAsync(
                It.IsAny<Empty>(), It.IsAny<Metadata>(), It.IsAny<DateTime?>(), It.IsAny<CancellationToken>()))
            .Returns(GrpcCallHelpers.AsyncUnary(new SearchFilterOptions
            {
                Tags = { new SearchFilterTag { Id = Guid.NewGuid().ToString(), Name = "Фото", Color = "#123456", FileCount = 8 } }
            }));
        var (app, torrent, configuration) = await StartAsync(files.Object);
        await using var appLifetime = app;
        using var client = new HttpClient { BaseAddress = new Uri(app.Urls.Single()) };

        using var anonymous = await client.GetAsync("/api/search/filters");
        anonymous.StatusCode.Should().Be(HttpStatusCode.Unauthorized);

        using var filtersRequest = Authenticated(HttpMethod.Get, "/api/search/filters");
        using var filtersResponse = await client.SendAsync(filtersRequest);
        filtersResponse.StatusCode.Should().Be(HttpStatusCode.OK);
        var body = await filtersResponse.Content.ReadFromJsonAsync<FilterBody>();
        body!.Tags.Should().ContainSingle().Which.FileCount.Should().Be(8);

        using var filteredTrash = Authenticated(HttpMethod.Get, "/api/search?tag=" + Guid.NewGuid() + "&rating=3&section=trash");
        using var trashResponse = await client.SendAsync(filteredTrash);
        trashResponse.StatusCode.Should().Be(HttpStatusCode.OK);
        (await trashResponse.Content.ReadFromJsonAsync<SearchBody>())!.Sections.Should().BeEmpty();

        files.Verify(x => x.GetSearchFilterOptionsAsync(
            It.IsAny<Empty>(), It.IsAny<Metadata>(), It.IsAny<DateTime?>(), It.IsAny<CancellationToken>()), Times.Once);
        files.VerifyNoOtherCalls();
        torrent.VerifyNoOtherCalls();
        configuration.VerifyNoOtherCalls();
    }

    [Fact]
    public async Task ReplaceSearchMetadata_AbsentRatingRemainsAbsentInProtoRequest()
    {
        ReplaceFileSearchMetadataRequest? captured = null;
        var files = new Mock<SearchApi.SearchApiClient>(MockBehavior.Strict);
        files.Setup(x => x.ReplaceFileSearchMetadataAsync(
                It.IsAny<ReplaceFileSearchMetadataRequest>(), It.IsAny<Metadata>(), It.IsAny<DateTime?>(), It.IsAny<CancellationToken>()))
            .Returns<ReplaceFileSearchMetadataRequest, Metadata, DateTime?, CancellationToken>((request, _, _, _) =>
            {
                captured = request;
                return GrpcCallHelpers.AsyncUnary(new FileSearchMetadata { Alias = "отчёт", Rating = 4 });
            });
        var (app, torrent, configuration) = await StartAsync(files.Object);
        await using var appLifetime = app;
        using var client = new HttpClient { BaseAddress = new Uri(app.Urls.Single()) };

        using var request = Authenticated(HttpMethod.Put, "/api/files/" + Guid.NewGuid() + "/search-metadata");
        request.Content = JsonContent.Create(new { alias = "отчёт", tags = Array.Empty<string>() });
        using var response = await client.SendAsync(request);

        response.StatusCode.Should().Be(HttpStatusCode.OK);
        (await response.Content.ReadFromJsonAsync<MetadataBody>())!.Rating.Should().Be(4);
        captured.Should().NotBeNull();
        captured!.HasRating.Should().BeFalse("старые Web payloads must preserve the stored rating");
        captured.Alias.Should().Be("отчёт");
        torrent.VerifyNoOtherCalls();
        configuration.VerifyNoOtherCalls();
    }

    [Fact]
    public async Task Search_InvalidTagOrRatingIsReturnedAsHttpBadRequest()
    {
        SearchRequest? captured = null;
        var files = new Mock<SearchApi.SearchApiClient>(MockBehavior.Strict);
        files.Setup(x => x.SearchAsync(
                It.IsAny<SearchRequest>(), It.IsAny<Metadata>(), It.IsAny<DateTime?>(), It.IsAny<CancellationToken>()))
            .Returns<SearchRequest, Metadata, DateTime?, CancellationToken>((request, _, _, _) =>
            {
                captured = request;
                return new AsyncUnaryCall<SearchResponse>(
                    Task.FromException<SearchResponse>(new RpcException(new Status(StatusCode.InvalidArgument, "bad filter"))),
                    Task.FromResult(new Metadata()), () => Status.DefaultSuccess, () => new Metadata(), () => { });
            });
        var (app, torrent, configuration) = await StartAsync(files.Object);
        await using var appLifetime = app;
        using var client = new HttpClient { BaseAddress = new Uri(app.Urls.Single()) };

        using var request = Authenticated(HttpMethod.Get, "/api/search?tag=not-a-uuid&rating=6");
        using var response = await client.SendAsync(request);

        response.StatusCode.Should().Be(HttpStatusCode.BadRequest);
        captured.Should().NotBeNull();
        captured!.TagIds.Should().Equal("not-a-uuid");
        captured.HasRating.Should().BeTrue();
        captured.Rating.Should().Be(6);
        torrent.VerifyNoOtherCalls();
        configuration.VerifyNoOtherCalls();
    }

    [Fact]
    public async Task Search_EmptyQueryForwardsFiltersAndOnlyFileSections()
    {
        SearchRequest? captured = null;
        var files = new Mock<SearchApi.SearchApiClient>(MockBehavior.Strict);
        files.Setup(x => x.SearchAsync(
                It.IsAny<SearchRequest>(), It.IsAny<Metadata>(), It.IsAny<DateTime?>(), It.IsAny<CancellationToken>()))
            .Returns<SearchRequest, Metadata, DateTime?, CancellationToken>((request, _, _, _) =>
            {
                captured = request;
                return GrpcCallHelpers.AsyncUnary(new SearchResponse { FiltersApplied = true });
            });
        var (app, torrent, configuration) = await StartAsync(files.Object);
        await using var appLifetime = app;
        using var client = new HttpClient { BaseAddress = new Uri(app.Urls.Single()) };
        var firstTag = Guid.NewGuid();
        var secondTag = Guid.NewGuid();

        using var request = Authenticated(HttpMethod.Get,
            $"/api/search?tag={firstTag}&tag={secondTag}&rating=3");
        using var response = await client.SendAsync(request);

        response.StatusCode.Should().Be(HttpStatusCode.OK);
        captured.Should().NotBeNull();
        captured!.Query.Should().BeEmpty();
        captured.TagIds.Should().Equal(firstTag.ToString(), secondTag.ToString());
        captured.HasRating.Should().BeTrue();
        captured.Rating.Should().Be(3);
        captured.Pages.Select(x => x.Section).Should().Equal(
            SearchSection.Photos, SearchSection.Videos, SearchSection.Files, SearchSection.Tracks);
        torrent.VerifyNoOtherCalls();
        configuration.VerifyNoOtherCalls();
    }

    [Fact]
    public async Task Search_WhenFilesDoesNotApplyFilters_ReturnsServiceUnavailable()
    {
        var files = new Mock<SearchApi.SearchApiClient>(MockBehavior.Strict);
        files.Setup(x => x.SearchAsync(
                It.IsAny<SearchRequest>(), It.IsAny<Metadata>(), It.IsAny<DateTime?>(), It.IsAny<CancellationToken>()))
            .Returns(GrpcCallHelpers.AsyncUnary(new SearchResponse
            {
                Sections = { new SearchSectionResult { Section = SearchSection.Files } }
            }));
        var (app, torrent, configuration) = await StartAsync(files.Object);
        await using var appLifetime = app;
        using var client = new HttpClient { BaseAddress = new Uri(app.Urls.Single()) };

        using var request = Authenticated(HttpMethod.Get, "/api/search?tag=" + Guid.NewGuid());
        using var response = await client.SendAsync(request);

        response.StatusCode.Should().Be(HttpStatusCode.ServiceUnavailable);
        torrent.VerifyNoOtherCalls();
        configuration.VerifyNoOtherCalls();
    }

    private async Task<(WebApplication App, Mock<TorrentApi.TorrentApiClient> Torrent, Mock<ConfigurationApi.ConfigurationApiClient> Configuration)>
        StartAsync(SearchApi.SearchApiClient files)
    {
        var builder = WebApplication.CreateBuilder();
        builder.WebHost.UseUrls("http://127.0.0.1:0");
        builder.Logging.ClearProviders();
        var config = new ConfigurationBuilder().AddInMemoryCollection(new Dictionary<string, string?>
        {
            [RsaJwtKeys.PublicKeyConfigKey] = _keys.PublicKeyFile,
            ["JwtSettings:Issuer"] = "bark",
            ["JwtSettings:Audience"] = "bark"
        }).Build();
        var auth = new AuthGateway(new Mock<IdentityApi.IdentityApiClient>(MockBehavior.Strict).Object,
            new TokenRevocationCache(), config, NullLogger<AuthGateway>.Instance);
        var torrent = new Mock<TorrentApi.TorrentApiClient>(MockBehavior.Strict);
        var configuration = new Mock<ConfigurationApi.ConfigurationApiClient>(MockBehavior.Strict);
        builder.Services.AddSingleton(auth);
        builder.Services.AddSingleton(files);
        builder.Services.AddSingleton(torrent.Object);
        builder.Services.AddSingleton(new FeatureConfigurationGateway(configuration.Object, config,
            NullLogger<FeatureConfigurationGateway>.Instance));
        var app = builder.Build();
        app.MapSearchEndpoints();
        await app.StartAsync();
        return (app, torrent, configuration);
    }

    private HttpRequestMessage Authenticated(HttpMethod method, string path)
    {
        var request = new HttpRequestMessage(method, path);
        request.Headers.Add("Cookie", AuthGateway.AccessCookie + "=" + CreateJwt());
        return request;
    }

    private string CreateJwt()
        => _keys.IssueToken([
            new Claim(IdentityClaims.UserId, "42"),
            new Claim(IdentityClaims.TokenType, TokenType.User.ToString())],
            expires: DateTime.UtcNow.AddHours(1), issuer: "bark", audience: "bark");

    public void Dispose() => _keys.Dispose();

    private sealed record FilterBody(FilterTag[] Tags);
    private sealed record FilterTag(string Id, string Name, string Color, long FileCount);
    private sealed record SearchBody(SearchSectionBody[] Sections);
    private sealed record SearchSectionBody(string Key);
    private sealed record MetadataBody(string Alias, string[] Tags, int Rating);
}
