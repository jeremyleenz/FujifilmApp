#include "render.h"
#include <cstdlib>
#include <exception>
#include <iostream>

int main(int argc, char* argv[]) {
    if (argc != 9 && argc != 10 && argc != 20 && argc != 24 && argc != 69 && argc != 1093) {
        std::cerr << "Usage: fieldraw source.dng result.jpg look colour tone strength ev maxEdge [recipeVersion [captureLook p10 ... p90 [left top right bottom [45 RGB quantiles [1024 regional means]]]]]\n";
        return 2;
    }
    try {
        CaptureLight light;
        light.neutralReference = argc >= 10 && std::atoi(argv[9]) >= 6;
        if (argc >= 20) {
            light.look = std::atoi(argv[10]);
            for (size_t i = 0; i < light.deciles.size(); ++i)
                light.deciles[i] = std::atoi(argv[11 + i]);
        }
        if (argc >= 24) {
            for (size_t i = 0; i < light.crop.size(); ++i)
                light.crop[i] = std::atoi(argv[20 + i]);
        }
        if (argc >= 69) {
            for (size_t i = 0; i < light.channelLevels.size(); ++i)
                light.channelLevels[i] = std::atoi(argv[24 + i]);
        }
        if (argc == 1093) {
            light.regions.reserve(1024);
            for (int i = 69; i < argc; ++i) light.regions.push_back(std::atoi(argv[i]));
        }
        const auto result = renderDng(argv[1], argv[2], {
            std::atoi(argv[3]), argc >= 10 ? std::atoi(argv[9]) : 5,
            std::strtof(argv[4], nullptr), std::strtof(argv[5], nullptr),
            std::strtof(argv[6], nullptr), std::strtof(argv[7], nullptr)}, std::atoi(argv[8]), light);
        std::cout << result.width << ' ' << result.height << ' ' << result.elapsedMs << '\n';
        return 0;
    } catch (const std::exception& error) {
        std::cerr << error.what() << '\n';
        return 1;
    }
}
