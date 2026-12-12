using System;
using Microsoft.EntityFrameworkCore.Migrations;

#nullable disable

namespace BarkCloud.Files.Persistence.Migrations
{
    /// <inheritdoc />
    public partial class AddFileRatings : Migration
    {
        /// <inheritdoc />
        protected override void Up(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.CreateTable(
                name: "FileRatings",
                columns: table => new
                {
                    OwnerId = table.Column<long>(type: "bigint", nullable: false),
                    FileId = table.Column<Guid>(type: "uuid", nullable: false),
                    Value = table.Column<int>(type: "integer", nullable: false)
                },
                constraints: table =>
                {
                    table.PrimaryKey("PK_FileRatings", x => new { x.OwnerId, x.FileId });
                    table.CheckConstraint("CK_FileRatings_Value", "\"Value\" >= 1 AND \"Value\" <= 5");
                    table.ForeignKey(
                        name: "FK_FileRatings_UploadedFiles_FileId",
                        column: x => x.FileId,
                        principalTable: "UploadedFiles",
                        principalColumn: "Id",
                        onDelete: ReferentialAction.Cascade);
                });

            migrationBuilder.CreateIndex(
                name: "IX_FileRatings_FileId",
                table: "FileRatings",
                column: "FileId");

            migrationBuilder.CreateIndex(
                name: "IX_FileRatings_OwnerId_Value_FileId",
                table: "FileRatings",
                columns: new[] { "OwnerId", "Value", "FileId" });
        }

        /// <inheritdoc />
        protected override void Down(MigrationBuilder migrationBuilder)
        {
            migrationBuilder.DropTable(
                name: "FileRatings");
        }
    }
}
