namespace BarkCloud.Shared.Identity.Tests;

public class ServiceCredentialRegistryTests
{
    [Fact]
    public void Parse_SkipsMalformedEntriesWithoutDisclosingTheirContents()
    {
        var warnings = new List<string>();
        var entries = ServiceCredentialRegistry.Parse(
            "private-bare;private-name=private-secret;private-empty=;Web=valid==", warnings.Add);

        Assert.Equal((ServiceId.Web, "valid=="), Assert.Single(entries));
        Assert.Equal(3, warnings.Count);
        Assert.All(warnings, warning => Assert.DoesNotContain("private", warning));
    }
}
