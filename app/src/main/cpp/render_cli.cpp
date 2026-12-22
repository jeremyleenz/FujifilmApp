#include "render.h"
#include <cstdlib>
#include <exception>
#include <iostream>

int main(int argc, char* argv[]) {
    if (argc != 9 && argc != 10) {
        std::cerr << "Usage: fieldraw source.dng result.jpg look colour tone strength ev maxEdge [recipeVersion]\n";
        return 2;
    }
    try {
        const auto result = renderDng(argv[1], argv[2], {
            std::atoi(argv[3]), argc == 10 ? std::atoi(argv[9]) : 1,
            std::strtof(argv[4], nullptr), std::strtof(argv[5], nullptr),
            std::strtof(argv[6], nullptr), std::strtof(argv[7], nullptr)}, std::atoi(argv[8]));
        std::cout << result.width << ' ' << result.height << ' ' << result.elapsedMs << '\n';
        return 0;
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
